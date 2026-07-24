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
 * Anthropic Claude Messages API (vision) figure alt-text provider.
 */
@Service
public class ClaudeAltTextService implements FigureAltTextProvider {

    private static final Logger log = LoggerFactory.getLogger(ClaudeAltTextService.class);
    public static final String PROVIDER_ID = "claude";

    private final DocIntelligenceProperties properties;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    private final AtomicLong nextAllowedAtMs = new AtomicLong(0);

    public ClaudeAltTextService(DocIntelligenceProperties properties, ObjectMapper objectMapper) {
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
    public String displayName() { return "Anthropic Claude"; }

    @Override
    public boolean isConfigured() {
        DocIntelligenceProperties.Claude cfg = properties.getClaude();
        return cfg != null && cfg.getApiKey() != null && !cfg.getApiKey().isEmpty();
    }

    @Override
    public boolean isDebug() {
        return properties.getAlttext() != null && properties.getAlttext().isDebug();
    }

    @Override
    public String defaultModel() {
        DocIntelligenceProperties.Claude cfg = properties.getClaude();
        return cfg != null && cfg.getModel() != null && !cfg.getModel().isBlank()
                ? cfg.getModel() : "claude-sonnet-4-20250514";
    }

    @Override
    public List<String> suggestedModels() {
        return List.of(
                "claude-sonnet-4-20250514",
                "claude-3-5-sonnet-latest",
                "claude-3-5-haiku-latest",
                "claude-3-opus-latest"
        );
    }

    @Override
    public FigureAltTextResult generateForFigure(FigureContextExtractor.FigureContext ctx,
                                                byte[] pngBytes,
                                                Path debugDir,
                                                String modelOverride) {
        if (!isConfigured()) {
            throw new IllegalStateException("Claude API key (doci.claude.api_key) is not configured");
        }
        Objects.requireNonNull(ctx, "ctx");
        if (pngBytes == null || pngBytes.length == 0) {
            log.warn("Claude alt-text: empty crop for figure {}; skipping", ctx.figureId);
            return null;
        }

        DocIntelligenceProperties.Claude cfg = properties.getClaude();
        String model = (modelOverride != null && !modelOverride.isBlank()) ? modelOverride.trim() : defaultModel();
        String userText = FigureAltTextPrompts.buildUserText(ctx);
        ObjectNode body = buildRequestBody(model, userText, pngBytes, cfg.getMaxTokens());

        if (isDebug() && debugDir != null) {
            writeBytes(debugDir, ctx.figureId + ".png", pngBytes);
            ObjectNode redacted = body.deepCopy();
            redactImage(redacted);
            writePrettyJson(debugDir, ctx.figureId + ".prompt", redacted);
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("x-api-key", cfg.getApiKey());
        headers.set("anthropic-version",
                cfg.getApiVersion() != null ? cfg.getApiVersion() : "2023-06-01");
        HttpEntity<String> entity;
        try {
            entity = new HttpEntity<>(objectMapper.writeValueAsString(body), headers);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize Claude request", e);
        }

        int maxRetries = Math.max(0, cfg.getMaxRetries());
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            pace(cfg.getMinIntervalMs());
            try {
                ResponseEntity<String> response =
                        restTemplate.postForEntity(cfg.getApiUrl(), entity, String.class);
                String rawBody = response.getBody();
                if (rawBody == null || !response.getStatusCode().is2xxSuccessful()) {
                    log.warn("Claude alt-text non-2xx for figure {}: HTTP {}", ctx.figureId, response.getStatusCode());
                    return null;
                }
                if (isDebug() && debugDir != null) {
                    writeText(debugDir, ctx.figureId + ".response.json", rawBody);
                }
                FigureAltTextResult parsed = parseClaudeEnvelope(rawBody, model);
                if (parsed != null && isDebug() && debugDir != null) {
                    writeText(debugDir, ctx.figureId + ".alt.txt",
                            "provider: claude\nmodel: " + model + "\nshortAlt: " + parsed.shortAlt + "\n");
                }
                return parsed;
            } catch (HttpStatusCodeException e) {
                if (!isRetryable(e.getStatusCode()) || attempt >= maxRetries) {
                    log.warn("Claude alt-text failed for figure {} (HTTP {}): {}",
                            ctx.figureId, e.getStatusCode().value(), truncate(e.getResponseBodyAsString(), 240));
                    return null;
                }
                sleepQuietly(500L << Math.min(attempt, 6));
            } catch (Exception e) {
                log.warn("Claude alt-text request failed for figure {}", ctx.figureId, e);
                return null;
            }
        }
        return null;
    }

    private ObjectNode buildRequestBody(String model, String userText, byte[] pngBytes, int maxTokens) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", model);
        root.put("max_tokens", Math.max(256, maxTokens));
        root.put("system", FigureAltTextPrompts.systemPrompt());
        ArrayNode messages = root.putArray("messages");
        ObjectNode user = messages.addObject();
        user.put("role", "user");
        ArrayNode content = user.putArray("content");

        ObjectNode img = content.addObject();
        img.put("type", "image");
        ObjectNode source = img.putObject("source");
        source.put("type", "base64");
        source.put("media_type", "image/png");
        source.put("data", Base64.getEncoder().encodeToString(pngBytes));

        ObjectNode text = content.addObject();
        text.put("type", "text");
        text.put("text", userText);
        return root;
    }

    private FigureAltTextResult parseClaudeEnvelope(String rawBody, String model) {
        try {
            JsonNode root = objectMapper.readTree(rawBody);
            JsonNode content = root.path("content");
            if (!content.isArray() || content.size() == 0) return null;
            StringBuilder text = new StringBuilder();
            for (JsonNode block : content) {
                if ("text".equals(block.path("type").asText())) {
                    text.append(block.path("text").asText(""));
                }
            }
            return FigureAltTextPrompts.parsePayloadJson(
                    objectMapper, text.toString(), rawBody, PROVIDER_ID, model);
        } catch (Exception e) {
            log.warn("Claude alt-text: failed to parse response: {}", e.getMessage());
            return null;
        }
    }

    private static void redactImage(ObjectNode body) {
        JsonNode messages = body.path("messages");
        if (!messages.isArray()) return;
        for (JsonNode m : messages) {
            JsonNode content = m.path("content");
            if (!content.isArray()) continue;
            for (JsonNode c : content) {
                JsonNode source = c.path("source");
                if (source instanceof ObjectNode) {
                    ((ObjectNode) source).put("data", "<elided base64 image>");
                }
            }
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
