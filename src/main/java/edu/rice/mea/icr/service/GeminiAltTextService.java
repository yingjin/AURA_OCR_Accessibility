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

/**
 * Google Gemini generateContent (vision) figure alt-text provider.
 */
@Service
public class GeminiAltTextService implements FigureAltTextProvider {

    private static final Logger log = LoggerFactory.getLogger(GeminiAltTextService.class);
    public static final String PROVIDER_ID = "gemini";

    private final DocIntelligenceProperties properties;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    private final AtomicLong nextAllowedAtMs = new AtomicLong(0);

    public GeminiAltTextService(DocIntelligenceProperties properties, ObjectMapper objectMapper) {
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
    public String displayName() { return "Google Gemini"; }

    @Override
    public boolean isConfigured() {
        DocIntelligenceProperties.Gemini cfg = properties.getGemini();
        return cfg != null && cfg.getApiKey() != null && !cfg.getApiKey().isEmpty();
    }

    @Override
    public boolean isDebug() {
        return properties.getAlttext() != null && properties.getAlttext().isDebug();
    }

    @Override
    public String defaultModel() {
        DocIntelligenceProperties.Gemini cfg = properties.getGemini();
        return cfg != null && cfg.getModel() != null && !cfg.getModel().isBlank()
                ? cfg.getModel() : "gemini-2.0-flash";
    }

    @Override
    public List<String> suggestedModels() {
        return List.of("gemini-2.0-flash", "gemini-2.5-flash", "gemini-1.5-pro", "gemini-1.5-flash");
    }

    @Override
    public FigureAltTextResult generateForFigure(FigureContextExtractor.FigureContext ctx,
                                                byte[] pngBytes,
                                                Path debugDir,
                                                String modelOverride) {
        if (!isConfigured()) {
            throw new IllegalStateException("Gemini API key (doci.gemini.api_key) is not configured");
        }
        Objects.requireNonNull(ctx, "ctx");
        if (pngBytes == null || pngBytes.length == 0) {
            log.warn("Gemini alt-text: empty crop for figure {}; skipping", ctx.figureId);
            return null;
        }

        DocIntelligenceProperties.Gemini cfg = properties.getGemini();
        String model = (modelOverride != null && !modelOverride.isBlank()) ? modelOverride.trim() : defaultModel();
        String userText = FigureAltTextPrompts.buildUserText(ctx);
        ObjectNode body = buildRequestBody(userText, pngBytes);

        if (isDebug() && debugDir != null) {
            writeBytes(debugDir, ctx.figureId + ".png", pngBytes);
            writePrettyJson(debugDir, ctx.figureId + ".prompt", body.deepCopy());
        }

        String base = cfg.getApiUrl() != null ? cfg.getApiUrl().replaceAll("/$", "") : "";
        String url = base + "/" + model + ":generateContent?key=" + cfg.getApiKey();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<String> entity;
        try {
            entity = new HttpEntity<>(objectMapper.writeValueAsString(body), headers);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize Gemini request", e);
        }

        int maxRetries = Math.max(0, cfg.getMaxRetries());
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            pace(cfg.getMinIntervalMs());
            try {
                ResponseEntity<String> response = restTemplate.postForEntity(url, entity, String.class);
                String rawBody = response.getBody();
                if (rawBody == null || !response.getStatusCode().is2xxSuccessful()) {
                    log.warn("Gemini alt-text non-2xx for figure {}: HTTP {}", ctx.figureId, response.getStatusCode());
                    return null;
                }
                if (isDebug() && debugDir != null) {
                    writeText(debugDir, ctx.figureId + ".response.json", rawBody);
                }
                FigureAltTextResult parsed = parseGeminiEnvelope(rawBody, model);
                if (parsed != null && isDebug() && debugDir != null) {
                    writeText(debugDir, ctx.figureId + ".alt.txt",
                            "provider: gemini\nmodel: " + model + "\nshortAlt: " + parsed.shortAlt + "\n");
                }
                return parsed;
            } catch (HttpStatusCodeException e) {
                if (!isRetryable(e.getStatusCode()) || attempt >= maxRetries) {
                    log.warn("Gemini alt-text failed for figure {} (HTTP {}): {}",
                            ctx.figureId, e.getStatusCode().value(), truncate(e.getResponseBodyAsString(), 240));
                    return null;
                }
                sleepQuietly(500L << Math.min(attempt, 6));
            } catch (Exception e) {
                log.warn("Gemini alt-text request failed for figure {}", ctx.figureId, e);
                return null;
            }
        }
        return null;
    }

    private ObjectNode buildRequestBody(String userText, byte[] pngBytes) {
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode system = root.putObject("systemInstruction");
        ArrayNode sysParts = system.putArray("parts");
        sysParts.addObject().put("text", FigureAltTextPrompts.systemPrompt());

        ArrayNode contents = root.putArray("contents");
        ObjectNode user = contents.addObject();
        user.put("role", "user");
        ArrayNode parts = user.putArray("parts");
        parts.addObject().put("text", userText);
        ObjectNode inline = parts.addObject().putObject("inline_data");
        inline.put("mime_type", "image/png");
        inline.put("data", Base64.getEncoder().encodeToString(pngBytes));

        ObjectNode gen = root.putObject("generationConfig");
        gen.put("responseMimeType", "application/json");
        return root;
    }

    private FigureAltTextResult parseGeminiEnvelope(String rawBody, String model) {
        try {
            JsonNode root = objectMapper.readTree(rawBody);
            JsonNode candidates = root.path("candidates");
            if (!candidates.isArray() || candidates.size() == 0) return null;
            JsonNode parts = candidates.get(0).path("content").path("parts");
            if (!parts.isArray() || parts.size() == 0) return null;
            StringBuilder text = new StringBuilder();
            for (JsonNode p : parts) {
                text.append(p.path("text").asText(""));
            }
            return FigureAltTextPrompts.parsePayloadJson(
                    objectMapper, text.toString(), rawBody, PROVIDER_ID, model);
        } catch (Exception e) {
            log.warn("Gemini alt-text: failed to parse response: {}", e.getMessage());
            return null;
        }
    }

    private void pace(long minIntervalMs) {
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

    private static boolean isRetryable(HttpStatus status) {
        return status == HttpStatus.TOO_MANY_REQUESTS
                || status == HttpStatus.SERVICE_UNAVAILABLE
                || status == HttpStatus.GATEWAY_TIMEOUT
                || status == HttpStatus.BAD_GATEWAY;
    }

    private static void sleepQuietly(long ms) {
        try { Thread.sleep(Math.max(0L, ms)); }
        catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String oneLine = s.replace('\n', ' ');
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max) + "…";
    }

    private void writePrettyJson(Path dir, String name, JsonNode node) {
        try {
            Files.createDirectories(dir);
            Files.write(dir.resolve(name + ".json"),
                    objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(node));
        } catch (Exception e) {
            log.warn("writePrettyJson failed: {}", e.getMessage());
        }
    }

    private static void writeBytes(Path dir, String fileName, byte[] bytes) {
        try {
            Files.createDirectories(dir);
            Files.write(dir.resolve(fileName), bytes);
        } catch (Exception e) {
            log.warn("writeBytes failed: {}", e.getMessage());
        }
    }

    private static void writeText(Path dir, String fileName, String text) {
        try {
            Files.createDirectories(dir);
            Files.write(dir.resolve(fileName), text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            log.warn("writeText failed: {}", e.getMessage());
        }
    }
}
