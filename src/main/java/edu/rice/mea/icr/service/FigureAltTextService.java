package edu.rice.mea.icr.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Routes figure alt-text generation to the configured vision LLM provider
 * (OpenAI, Gemini, or Claude).
 */
@Service
public class FigureAltTextService {

    private final DocIntelligenceProperties properties;
    private final Map<String, FigureAltTextProvider> providers = new LinkedHashMap<>();

    public FigureAltTextService(DocIntelligenceProperties properties,
                               OpenAiAltTextService openAi,
                               GeminiAltTextService gemini,
                               ClaudeAltTextService claude) {
        this.properties = Objects.requireNonNull(properties);
        providers.put(openAi.id(), openAi);
        providers.put(gemini.id(), gemini);
        providers.put(claude.id(), claude);
    }

    public String normalizeProvider(String providerId) {
        if (providerId == null || providerId.isBlank()) {
            String def = properties.getAlttext() != null
                    ? properties.getAlttext().getDefaultProvider() : "openai";
            return normalizeProvider(def);
        }
        String id = providerId.trim().toLowerCase(Locale.ROOT);
        if ("google".equals(id) || "google-gemini".equals(id)) return GeminiAltTextService.PROVIDER_ID;
        if ("anthropic".equals(id)) return ClaudeAltTextService.PROVIDER_ID;
        if (providers.containsKey(id)) return id;
        return OpenAiAltTextService.PROVIDER_ID;
    }

    public FigureAltTextProvider getProvider(String providerId) {
        return providers.get(normalizeProvider(providerId));
    }

    public boolean isProviderConfigured(String providerId) {
        FigureAltTextProvider p = getProvider(providerId);
        return p != null && p.isConfigured();
    }

    /** True when at least one vision provider has an API key configured. */
    public boolean anyConfigured() {
        for (FigureAltTextProvider p : providers.values()) {
            if (p.isConfigured()) return true;
        }
        return false;
    }

    public List<Map<String, Object>> listProvidersForUi() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (FigureAltTextProvider p : providers.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", p.id());
            row.put("label", p.displayName());
            row.put("configured", p.isConfigured());
            row.put("defaultModel", p.defaultModel());
            row.put("suggestedModels", p.suggestedModels());
            out.add(row);
        }
        return out;
    }

    public String defaultProviderId() {
        String preferred = normalizeProvider(
                properties.getAlttext() != null ? properties.getAlttext().getDefaultProvider() : null);
        if (isProviderConfigured(preferred)) return preferred;
        for (FigureAltTextProvider p : providers.values()) {
            if (p.isConfigured()) return p.id();
        }
        return preferred;
    }
}
