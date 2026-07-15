package edu.rice.mea.icr.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Calls the OpenAI Chat Completions API (vision-capable model) to generate
 * accessible alt text for a figure.
 *
 * The request is multimodal: a JSON-only system prompt + a user message that
 * contains the assembled context bundle and a base64-embedded PNG crop.
 *
 * The model is asked to return a strict JSON object with:
 *   - figureType        (chart | diagram | photograph | equation | table | workflow | screenshot | map | other)
 *   - shortAlt          (1–2 concise sentences for the PDF's /Alt entry)
 *   - extendedDescription (longer explanation; optional, may be empty)
 *   - uncertainty       (anything illegible or unclear; optional)
 *   - confidence        (0.0–1.0)
 *
 * When {@code doci.openai.debug=true}, every figure produces sidecar files in a
 * {@code figureAltText/} directory next to the layout JSON:
 *   - {@code <id>.png}             the cropped figure
 *   - {@code <id>.prompt.json}     the request payload (with image elided)
 *   - {@code <id>.response.json}   the raw OpenAI response body
 *   - {@code <id>.alt.txt}         the parsed alt text
 * Debug is off by default.
 */
@Service
public class OpenAiAltTextService {

    private static final Logger log = LoggerFactory.getLogger(OpenAiAltTextService.class);

    /** OpenAI error bodies: "Please try again in 403ms" / "in 1.2s". */
    private static final Pattern RETRY_AFTER =
            Pattern.compile("try again in ([0-9]+(?:\\.[0-9]+)?)(ms|s)", Pattern.CASE_INSENSITIVE);

    private final DocIntelligenceProperties properties;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    /** Serializes figure calls across the JVM so batch TPM pacing is shared. */
    private final AtomicLong nextAllowedAtMs = new AtomicLong(0);

    public OpenAiAltTextService(DocIntelligenceProperties properties, ObjectMapper objectMapper) {
        this.properties = Objects.requireNonNull(properties);
        this.objectMapper = Objects.requireNonNull(objectMapper);
        // Explicit timeouts so a stalled OpenAI call can't hang the whole tagging
        // pipeline.  10 s to connect, 90 s to read (vision responses can be slow
        // when the model returns a long extended description).
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(10_000);
        rf.setReadTimeout(90_000);
        this.restTemplate = new RestTemplate(rf);
    }

    /** True if {@code doci.openai.api_key} is set. */
    public boolean isConfigured() {
        DocIntelligenceProperties.OpenAi cfg = properties.getOpenai();
        return cfg != null && cfg.getApiKey() != null && !cfg.getApiKey().isEmpty();
    }

    /** True when {@code doci.openai.debug=true} (writes figureAltText/* artifacts to disk). */
    public boolean isDebug() {
        DocIntelligenceProperties.OpenAi cfg = properties.getOpenai();
        return cfg != null && cfg.isDebug();
    }

    public static final class AltTextResult {
        public final String shortAlt;
        public final String extendedDescription;
        public final String figureType;
        public final String uncertainty;
        public final double confidence;
        public final String rawResponseJson;

        AltTextResult(String shortAlt, String extendedDescription, String figureType,
                      String uncertainty, double confidence, String rawResponseJson) {
            this.shortAlt = shortAlt;
            this.extendedDescription = extendedDescription;
            this.figureType = figureType;
            this.uncertainty = uncertainty;
            this.confidence = confidence;
            this.rawResponseJson = rawResponseJson;
        }
    }

    /**
     * Generates alt text for a single figure crop.
     *
     * @param ctx       layout-derived context bundle
     * @param pngBytes  PNG crop of the figure
     * @param debugDir  directory for debug artifacts (created if it doesn't exist; ignored when debug=false)
     */
    public AltTextResult generateForFigure(FigureContextExtractor.FigureContext ctx,
                                           byte[] pngBytes,
                                           Path debugDir) {
        if (!isConfigured()) {
            throw new IllegalStateException("OpenAI API key (doci.openai.api_key) is not configured");
        }
        Objects.requireNonNull(ctx, "ctx");
        if (pngBytes == null || pngBytes.length == 0) {
            log.warn("OpenAI alt-text: empty crop for figure {} (page {}); skipping", ctx.figureId, ctx.pageNumber);
            return null;
        }

        DocIntelligenceProperties.OpenAi cfg = properties.getOpenai();
        String userText = buildUserText(ctx);
        boolean smallGraphic = pageFraction(ctx) > 0 && pageFraction(ctx) < 0.03;
        // Small logos use low detail to cut TPM; charts/photos keep high detail.
        String detail = smallGraphic ? "low" : "high";
        ObjectNode requestBody = buildRequestBody(cfg.getModel(), userText, pngBytes, detail);

        // Debug artifact: prompt + crop image, written before the API call so
        // failures still leave behind enough to diagnose the input.
        if (cfg.isDebug() && debugDir != null) {
            writeDebug(debugDir, ctx.figureId, "png", pngBytes);
            ObjectNode redacted = redactImageForDebug(requestBody.deepCopy());
            writePrettyJson(debugDir, ctx.figureId + ".prompt", redacted);
        }

        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + cfg.getApiKey());
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<String> entity;
        try {
            entity = new HttpEntity<>(objectMapper.writeValueAsString(requestBody), headers);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize OpenAI request", e);
        }

        int maxRetries = Math.max(0, cfg.getMaxRetries());
        long t0 = System.currentTimeMillis();
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            paceRequests(cfg.getMinIntervalMs());
            try {
                ResponseEntity<String> response =
                        restTemplate.postForEntity(cfg.getApiUrl(), entity, String.class);
                long elapsed = System.currentTimeMillis() - t0;
                String rawBody = response.getBody();
                if (rawBody == null || !response.getStatusCode().is2xxSuccessful()) {
                    log.warn("OpenAI alt-text non-2xx for figure {}: HTTP {} ({} ms) body={}",
                            ctx.figureId, response.getStatusCode(), elapsed,
                            rawBody == null ? "<null>" : rawBody.substring(0, Math.min(200, rawBody.length())));
                    return null;
                }
                log.debug("OpenAI alt-text ok for figure {} in {} ms (attempt {})",
                        ctx.figureId, elapsed, attempt + 1);
                if (cfg.isDebug() && debugDir != null) {
                    writeText(debugDir, ctx.figureId + ".response.json", rawBody);
                }

                AltTextResult parsed = parseResponse(rawBody);
                if (parsed != null && cfg.isDebug() && debugDir != null) {
                    writeText(debugDir, ctx.figureId + ".alt.txt",
                            "shortAlt: " + parsed.shortAlt + "\n" +
                            "figureType: " + parsed.figureType + "\n" +
                            "extendedDescription: " + parsed.extendedDescription + "\n" +
                            "uncertainty: " + parsed.uncertainty + "\n" +
                            "confidence: " + parsed.confidence + "\n");
                }
                return parsed;
            } catch (HttpStatusCodeException e) {
                long waitMs = retryDelayMs(e, attempt);
                if (waitMs < 0 || attempt >= maxRetries) {
                    log.warn("OpenAI alt-text failed for figure {} after {} ms (HTTP {}): {}",
                            ctx.figureId, System.currentTimeMillis() - t0,
                            e.getStatusCode().value(),
                            truncate(e.getResponseBodyAsString(), 240));
                    return null;
                }
                log.info("OpenAI alt-text rate-limited for figure {} (HTTP {}); retry {}/{} in {} ms",
                        ctx.figureId, e.getStatusCode().value(),
                        attempt + 1, maxRetries, waitMs);
                sleepQuietly(waitMs);
            } catch (Exception e) {
                log.warn("OpenAI alt-text request failed for figure {} after {} ms",
                        ctx.figureId, System.currentTimeMillis() - t0, e);
                return null;
            }
        }
        return null;
    }

    /**
     * Ensures at least {@code minIntervalMs} between successive API calls so a
     * 300-figure document does not dump its TPM budget in a few seconds.
     */
    private void paceRequests(long minIntervalMs) {
        if (minIntervalMs <= 0) return;
        while (true) {
            long now = System.currentTimeMillis();
            long next = nextAllowedAtMs.get();
            long wait = next - now;
            if (wait <= 0) {
                if (nextAllowedAtMs.compareAndSet(next, now + minIntervalMs)) {
                    return;
                }
                continue;
            }
            sleepQuietly(wait);
        }
    }

    /**
     * @return milliseconds to wait before retry, or -1 if the error is not retryable
     */
    private static long retryDelayMs(HttpStatusCodeException e, int attempt) {
        HttpStatus status = e.getStatusCode();
        boolean retryable = status == HttpStatus.TOO_MANY_REQUESTS
                || status == HttpStatus.SERVICE_UNAVAILABLE
                || status == HttpStatus.GATEWAY_TIMEOUT
                || status == HttpStatus.BAD_GATEWAY;
        if (!retryable) return -1;

        String body = e.getResponseBodyAsString();
        Matcher m = RETRY_AFTER.matcher(body != null ? body : "");
        if (m.find()) {
            double amount = Double.parseDouble(m.group(1));
            String unit = m.group(2).toLowerCase();
            long ms = "s".equals(unit) ? Math.round(amount * 1000.0) : Math.round(amount);
            // Add a small cushion; OpenAI's "try again in Xms" is a lower bound.
            return Math.max(250L, ms + 150L);
        }
        String retryAfter = e.getResponseHeaders() != null
                ? e.getResponseHeaders().getFirst("Retry-After") : null;
        if (retryAfter != null) {
            try {
                return Math.max(250L, Long.parseLong(retryAfter.trim()) * 1000L);
            } catch (NumberFormatException ignored) {
            }
        }
        // Exponential backoff with jitter: 0.5s, 1s, 2s, …
        long base = 500L << Math.min(attempt, 6);
        long jitter = (long) (Math.random() * 250);
        return base + jitter;
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(Math.max(0L, ms));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String oneLine = s.replace('\n', ' ').replace('\r', ' ');
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max) + "…";
    }

    /**
     * Builds the user-message body from the original project prompt design
     * ({@code alternate-text-instruction.rtf}): caption > referencing paragraphs >
     * section heading > adjacent text, with the crop as ground truth.
     */
    private String buildUserText(FigureContextExtractor.FigureContext ctx) {
        StringBuilder sb = new StringBuilder();
        double pageFrac = pageFraction(ctx);
        boolean smallGraphic = pageFrac > 0 && pageFrac < 0.03;

        sb.append("Figure metadata:\n");
        sb.append("- id: ").append(blank(ctx.figureId)).append('\n');
        sb.append("- page: ").append(ctx.pageNumber).append('\n');
        if (pageFrac > 0) {
            sb.append("- size: covers about ")
              .append(Math.round(100.0 * pageFrac))
              .append("% of the page");
            if (smallGraphic) {
                sb.append(" (small graphic / icon / logo — describe the crop itself; "
                        + "do NOT paraphrase nearby body text)");
            }
            sb.append('\n');
        }
        if (!isBlank(ctx.sectionHeading)) {
            sb.append("- section: ").append(ctx.sectionHeading).append('\n');
        }
        if (!isBlank(ctx.caption)) {
            sb.append("\nFigure caption (highest-priority context):\n")
              .append(ctx.caption).append('\n');
        }
        appendNumberedList(sb, "Paragraphs that reference this figure (explain intended takeaway)",
                ctx.referencingParagraphs);
        // Adjacent body text often belongs to a different topic than a small logo
        // (e.g. org icon next to a heading); include it only for larger figures.
        if (!smallGraphic) {
            appendNumberedList(sb,
                    "Adjacent paragraphs (supporting context only — do not invent content from these)",
                    ctx.adjacentParagraphs);
        } else if (ctx.adjacentParagraphs != null && !ctx.adjacentParagraphs.isEmpty()) {
            sb.append("\nNote: adjacent page text was omitted because this is a small graphic; "
                    + "base the alt text on the image crop");
            if (!isBlank(ctx.caption)) sb.append(" and caption");
            sb.append(".\n");
        }
        sb.append("\nWrite alt text for the attached image crop. Return ONLY a JSON object with keys: ")
          .append("figureType, shortAlt, extendedDescription, uncertainty, confidence.");
        return sb.toString();
    }

    private static double pageFraction(FigureContextExtractor.FigureContext ctx) {
        if (ctx == null || ctx.bboxIn == null || ctx.bboxIn.length < 4) return 0;
        if (ctx.pageWidthIn <= 0 || ctx.pageHeightIn <= 0) return 0;
        double area = Math.max(0, ctx.bboxIn[2] - ctx.bboxIn[0])
                * Math.max(0, ctx.bboxIn[3] - ctx.bboxIn[1]);
        return area / (ctx.pageWidthIn * ctx.pageHeightIn);
    }

    private static void appendNumberedList(StringBuilder sb, String header, List<String> items) {
        if (items == null || items.isEmpty()) return;
        sb.append('\n').append(header).append(":\n");
        for (int i = 0; i < items.size(); i++) {
            sb.append(i + 1).append(". ").append(items.get(i)).append('\n');
        }
    }

    /**
     * Builds the multimodal chat-completion request body.  We use
     * {@code response_format: json_object} so the model can't drift into prose.
     */
    private ObjectNode buildRequestBody(String model, String userText, byte[] pngBytes, String detail) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", model);
        ObjectNode rf = root.putObject("response_format");
        rf.put("type", "json_object");
        ArrayNode messages = root.putArray("messages");

        ObjectNode system = messages.addObject();
        system.put("role", "system");
        system.put("content", systemPrompt());

        ObjectNode user = messages.addObject();
        user.put("role", "user");
        ArrayNode content = user.putArray("content");

        ObjectNode textPart = content.addObject();
        textPart.put("type", "text");
        textPart.put("text", userText);

        ObjectNode imgPart = content.addObject();
        imgPart.put("type", "image_url");
        ObjectNode imgUrl = imgPart.putObject("image_url");
        imgUrl.put("url", "data:image/png;base64," + Base64.getEncoder().encodeToString(pngBytes));
        imgUrl.put("detail", detail != null && !detail.isBlank() ? detail : "high");

        return root;
    }

    /**
     * System prompt restored from the project's original alt-text instructions
     * ({@code alternate-text-instruction.rtf} / {@code altertext-tool.txt}).
     * Surrounding text is supporting context; the crop is ground truth.
     */
    private static String systemPrompt() {
        return ""
                + "You write accessible alternate text for figures embedded in academic PDF documents.\n"
                + "Follow this project brief exactly.\n"
                + "\n"
                + "Goals for shortAlt (1–2 sentences):\n"
                + "(1) Identify what the figure is.\n"
                + "(2) Summarize its purpose.\n"
                + "(3) Help a screen-reader user decide whether to read the surrounding discussion.\n"
                + "\n"
                + "Examples:\n"
                + "Bad: \"Figure showing data.\"\n"
                + "Overly verbose / bad: copying the entire caption into shortAlt.\n"
                + "Better: \"Line chart comparing repository download counts across DSpace versions, "
                + "showing substantially lower counts after bot filtering in DSpace 9.\"\n"
                + "Then the user can continue into the caption/body for details.\n"
                + "\n"
                + "Classification first — set figureType to one of:\n"
                + "chart, diagram, photograph, equation, table, workflow, screenshot, map, logo, other.\n"
                + "Then adapt the description:\n"
                + "charts → summarize trends;\n"
                + "workflow diagrams → summarize process flow;\n"
                + "photos → identify salient subjects;\n"
                + "UI screenshots → identify interface purpose;\n"
                + "logos / icons / seals → name the organization or symbol visible IN THE CROP "
                + "(e.g. \"Science History Institute logo\"), not a paraphrase of nearby page text.\n"
                + "\n"
                + "CRITICAL ground-truth rule:\n"
                + "The attached image crop is the only visual evidence.\n"
                + "Caption and referencing paragraphs may clarify purpose;\n"
                + "adjacent page text is supporting context only.\n"
                + "Never invent subjects, institutions, topics, or findings that are not "
                + "visible in the crop or stated in the caption / figure references.\n"
                + "If the crop is a small logo or icon beside a heading, describe that logo/icon — "
                + "do not turn adjacent paragraphs into the alt text.\n"
                + "\n"
                + "Also return:\n"
                + "extendedDescription (optional longer detail),\n"
                + "uncertainty (illegible or unclear content),\n"
                + "confidence (0.0–1.0).\n"
                + "Return ONLY valid JSON with keys: "
                + "figureType, shortAlt, extendedDescription, uncertainty, confidence.";
    }

    /**
     * Parses the OpenAI envelope and extracts the structured alt-text fields.
     * The model returns its JSON inside {@code choices[0].message.content}.
     */
    private AltTextResult parseResponse(String rawBody) {
        try {
            JsonNode root = objectMapper.readTree(rawBody);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.size() == 0) return null;
            String content = choices.get(0).path("message").path("content").asText("");
            if (content.isEmpty()) return null;
            JsonNode payload = objectMapper.readTree(content);
            return new AltTextResult(
                    payload.path("shortAlt").asText(""),
                    payload.path("extendedDescription").asText(""),
                    payload.path("figureType").asText("other"),
                    payload.path("uncertainty").asText(""),
                    payload.path("confidence").asDouble(0.0),
                    rawBody
            );
        } catch (Exception e) {
            log.warn("OpenAI alt-text: failed to parse response: {}", e.getMessage());
            return null;
        }
    }

    /** Removes the base64 image payload so the on-disk prompt stays small. */
    private ObjectNode redactImageForDebug(ObjectNode body) {
        JsonNode messages = body.path("messages");
        if (messages.isArray()) {
            for (JsonNode m : messages) {
                JsonNode content = m.path("content");
                if (!content.isArray()) continue;
                for (JsonNode c : content) {
                    JsonNode imgUrl = c.path("image_url");
                    if (imgUrl instanceof ObjectNode) {
                        ((ObjectNode) imgUrl).put("url", "<elided base64 image>");
                    }
                }
            }
        }
        return body;
    }

    // ── debug artifact writers ──────────────────────────────────────────────

    private static void writeDebug(Path dir, String name, String ext, byte[] bytes) {
        try {
            Files.createDirectories(dir);
            Files.write(dir.resolve(name + "." + ext), bytes);
        } catch (Exception e) {
            log.warn("writeDebug failed for {}: {}", name, e.getMessage());
        }
    }

    private void writePrettyJson(Path dir, String name, JsonNode node) {
        try {
            Files.createDirectories(dir);
            byte[] bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(node);
            Files.write(dir.resolve(name + ".json"), bytes);
        } catch (Exception e) {
            log.warn("writePrettyJson failed for {}: {}", name, e.getMessage());
        }
    }

    private static void writeText(Path dir, String fileName, String text) {
        try {
            Files.createDirectories(dir);
            Files.write(dir.resolve(fileName), text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            log.warn("writeText failed for {}: {}", fileName, e.getMessage());
        }
    }

    // ── small string helpers ────────────────────────────────────────────────

    private static boolean isBlank(String s) { return s == null || s.trim().isEmpty(); }
    private static String  blank(String s)   { return s == null ? "" : s; }
}
