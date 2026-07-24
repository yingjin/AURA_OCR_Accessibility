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
 * OpenAI Chat Completions (vision) figure alt-text provider.
 */
@Service
public class OpenAiAltTextService implements FigureAltTextProvider {

    private static final Logger log = LoggerFactory.getLogger(OpenAiAltTextService.class);
    private static final Pattern RETRY_AFTER =
            Pattern.compile("try again in ([0-9]+(?:\\.[0-9]+)?)(ms|s)", Pattern.CASE_INSENSITIVE);

    public static final String PROVIDER_ID = "openai";

    private final DocIntelligenceProperties properties;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    private final AtomicLong nextAllowedAtMs = new AtomicLong(0);

    public OpenAiAltTextService(DocIntelligenceProperties properties, ObjectMapper objectMapper) {
        this.properties = Objects.requireNonNull(properties);
        this.objectMapper = Objects.requireNonNull(objectMapper);
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(10_000);
        rf.setReadTimeout(90_000);
        this.restTemplate = new RestTemplate(rf);
    }

    @Override
    public String id() { return PROVIDER_ID; }

    @Override
    public String displayName() { return "OpenAI"; }

    @Override
    public boolean isConfigured() {
        DocIntelligenceProperties.OpenAi cfg = properties.getOpenai();
        return cfg != null && cfg.getApiKey() != null && !cfg.getApiKey().isEmpty();
    }

    @Override
    public boolean isDebug() {
        if (properties.getAlttext() != null && properties.getAlttext().isDebug()) return true;
        DocIntelligenceProperties.OpenAi cfg = properties.getOpenai();
        return cfg != null && cfg.isDebug();
    }

    @Override
    public String defaultModel() {
        DocIntelligenceProperties.OpenAi cfg = properties.getOpenai();
        return cfg != null && cfg.getModel() != null && !cfg.getModel().isBlank()
                ? cfg.getModel() : "gpt-4o-mini";
    }

    @Override
    public List<String> suggestedModels() {
        return List.of("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini", "gpt-4.1");
    }

    /** Backward-compatible entry point (uses configured default model). */
    public FigureAltTextResult generateForFigure(FigureContextExtractor.FigureContext ctx,
                                                byte[] pngBytes,
                                                Path debugDir) {
        return generateForFigure(ctx, pngBytes, debugDir, null);
    }

    @Override
    public FigureAltTextResult generateForFigure(FigureContextExtractor.FigureContext ctx,
                                                byte[] pngBytes,
                                                Path debugDir,
                                                String modelOverride) {
        if (!isConfigured()) {
            throw new IllegalStateException("OpenAI API key (doci.openai.api_key) is not configured");
        }
        Objects.requireNonNull(ctx, "ctx");
        if (pngBytes == null || pngBytes.length == 0) {
            log.warn("OpenAI alt-text: empty crop for figure {} (page {}); skipping", ctx.figureId, ctx.pageNumber);
            return null;
        }

        DocIntelligenceProperties.OpenAi cfg = properties.getOpenai();
        String model = (modelOverride != null && !modelOverride.isBlank()) ? modelOverride.trim() : defaultModel();
        String userText = FigureAltTextPrompts.buildUserText(ctx);
        double pageFrac = FigureAltTextPrompts.pageFraction(ctx);
        boolean smallGraphic = pageFrac > 0 && pageFrac < 0.03;
        String detail = smallGraphic ? "low" : "high";
        ObjectNode requestBody = buildRequestBody(model, userText, pngBytes, detail);

        if (isDebug() && debugDir != null) {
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
                String rawBody = response.getBody();
                if (rawBody == null || !response.getStatusCode().is2xxSuccessful()) {
                    log.warn("OpenAI alt-text non-2xx for figure {}: HTTP {}",
                            ctx.figureId, response.getStatusCode());
                    return null;
                }
                if (isDebug() && debugDir != null) {
                    writeText(debugDir, ctx.figureId + ".response.json", rawBody);
                }
                FigureAltTextResult parsed = parseOpenAiEnvelope(rawBody, model);
                if (parsed != null && isDebug() && debugDir != null) {
                    writeText(debugDir, ctx.figureId + ".alt.txt",
                            "provider: openai\nmodel: " + model + "\n"
                                    + "shortAlt: " + parsed.shortAlt + "\n"
                                    + "figureType: " + parsed.figureType + "\n");
                }
                log.debug("OpenAI alt-text ok for figure {} in {} ms (attempt {})",
                        ctx.figureId, System.currentTimeMillis() - t0, attempt + 1);
                return parsed;
            } catch (HttpStatusCodeException e) {
                long waitMs = retryDelayMs(e, attempt);
                if (waitMs < 0 || attempt >= maxRetries) {
                    log.warn("OpenAI alt-text failed for figure {} (HTTP {}): {}",
                            ctx.figureId, e.getStatusCode().value(),
                            truncate(e.getResponseBodyAsString(), 240));
                    return null;
                }
                log.info("OpenAI alt-text rate-limited for figure {}; retry {}/{} in {} ms",
                        ctx.figureId, attempt + 1, maxRetries, waitMs);
                sleepQuietly(waitMs);
            } catch (Exception e) {
                log.warn("OpenAI alt-text request failed for figure {}", ctx.figureId, e);
                return null;
            }
        }
        return null;
    }

    private FigureAltTextResult parseOpenAiEnvelope(String rawBody, String model) {
        try {
            JsonNode root = objectMapper.readTree(rawBody);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.size() == 0) return null;
            String content = choices.get(0).path("message").path("content").asText("");
            return FigureAltTextPrompts.parsePayloadJson(objectMapper, content, rawBody, PROVIDER_ID, model);
        } catch (Exception e) {
            log.warn("OpenAI alt-text: failed to parse response: {}", e.getMessage());
            return null;
        }
    }

    private ObjectNode buildRequestBody(String model, String userText, byte[] pngBytes, String detail) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", model);
        ObjectNode rf = root.putObject("response_format");
        rf.put("type", "json_object");
        ArrayNode messages = root.putArray("messages");

        ObjectNode system = messages.addObject();
        system.put("role", "system");
        system.put("content", FigureAltTextPrompts.systemPrompt());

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

    private void paceRequests(long minIntervalMs) {
        if (minIntervalMs <= 0) return;
        while (true) {
            long now = System.currentTimeMillis();
            long next = nextAllowedAtMs.get();
            long wait = next - now;
            if (wait <= 0) {
                if (nextAllowedAtMs.compareAndSet(next, now + minIntervalMs)) return;
                continue;
            }
            sleepQuietly(wait);
        }
    }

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
        long base = 500L << Math.min(attempt, 6);
        return base + (long) (Math.random() * 250);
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
}
