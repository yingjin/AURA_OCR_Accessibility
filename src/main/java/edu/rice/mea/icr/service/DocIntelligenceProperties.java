package edu.rice.mea.icr.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "doci")
public class DocIntelligenceProperties {

    private String key;
    private String endpoint;
    private String baseDIR;

    /** Mathpix API: app_key (required). Optional app_id if Mathpix requires both. */
    private Mathpix mathpix = new Mathpix();

    /** OpenAI API (optional — figure alt text). */
    private OpenAi openai = new OpenAi();

    /** Google Gemini API (optional — figure alt text). */
    private Gemini gemini = new Gemini();

    /** Anthropic Claude API (optional — figure alt text). */
    private Claude claude = new Claude();

    /** Figure alt-text defaults (provider selection, debug). */
    private AltText alttext = new AltText();

    /** UI: which services appear in the Services tab (empty = all non-legacy services). */
    private Ui ui = new Ui();

    public static class AltText {
        /** Default provider id when the UI does not specify one: openai | gemini | claude */
        private String defaultProvider = "openai";
        /** Write figureAltText/* debug sidecars (applies to all providers). Default off. */
        private boolean debug = false;

        public String getDefaultProvider() { return defaultProvider; }
        public void setDefaultProvider(String defaultProvider) {
            this.defaultProvider = defaultProvider != null ? defaultProvider.trim() : "openai";
        }
        public boolean isDebug() { return debug; }
        public void setDebug(boolean debug) { this.debug = debug; }
    }

    public AltText getAlttext() { return alttext; }
    public void setAlttext(AltText alttext) { this.alttext = alttext != null ? alttext : new AltText(); }

    public static class Ui {
        /**
         * Comma-separated service ids for the Services tab dropdown.
         * When empty, all non-legacy services from {@link AuraServiceCatalog} are shown.
         */
        private java.util.List<String> displayServices = new java.util.ArrayList<>();

        public java.util.List<String> getDisplayServices() { return displayServices; }
        public void setDisplayServices(java.util.List<String> displayServices) {
            this.displayServices = displayServices != null ? displayServices : new java.util.ArrayList<>();
        }
    }

    public Ui getUi() { return ui; }
    public void setUi(Ui ui) { this.ui = ui != null ? ui : new Ui(); }

    public static class Mathpix {
        private String apiKey;
        private String appId;  // optional; some Mathpix accounts use app_id + app_key
        /** Generic Mathpix endpoint (e.g. /v3/text). */
        private String apiUrl = "https://api.mathpix.com/v3/text";
        /** Async PDF endpoint for submit/status/lines.json flow; returns pdf_id. */
        private String apiPdfUrl = "https://api.mathpix.com/v3/pdf";

        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getAppId() { return appId; }
        public void setAppId(String appId) { this.appId = appId; }
        public String getApiUrl() { return apiUrl; }
        public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }
        public String getApiPdfUrl() { return apiPdfUrl; }
        public void setApiPdfUrl(String apiPdfUrl) { this.apiPdfUrl = apiPdfUrl; }
    }

    public static class OpenAi {
        private String apiKey;
        /** Chat-completions endpoint (vision-capable). */
        private String apiUrl = "https://api.openai.com/v1/chat/completions";
        /** Vision-capable model. */
        private String model = "gpt-4o-mini";
        /** @deprecated use {@code doci.alttext.debug}; kept for backward compatibility. */
        private boolean debug = false;
        /** Retries for 429 / transient 5xx (alt-text batch jobs hit TPM limits). */
        private int maxRetries = 8;
        /** Minimum pause between figure requests so bulk jobs stay under TPM. */
        private long minIntervalMs = 400;

        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getApiUrl() { return apiUrl; }
        public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public boolean isDebug() { return debug; }
        public void setDebug(boolean debug) { this.debug = debug; }
        public int getMaxRetries() { return maxRetries; }
        public void setMaxRetries(int maxRetries) { this.maxRetries = maxRetries; }
        public long getMinIntervalMs() { return minIntervalMs; }
        public void setMinIntervalMs(long minIntervalMs) { this.minIntervalMs = minIntervalMs; }
    }

    public static class Gemini {
        private String apiKey;
        /**
         * Base URL for generateContent; model id is appended as
         * {@code {apiUrl}/{model}:generateContent}.
         */
        private String apiUrl = "https://generativelanguage.googleapis.com/v1beta/models";
        private String model = "gemini-2.0-flash";
        private int maxRetries = 8;
        private long minIntervalMs = 400;

        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getApiUrl() { return apiUrl; }
        public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public int getMaxRetries() { return maxRetries; }
        public void setMaxRetries(int maxRetries) { this.maxRetries = maxRetries; }
        public long getMinIntervalMs() { return minIntervalMs; }
        public void setMinIntervalMs(long minIntervalMs) { this.minIntervalMs = minIntervalMs; }
    }

    public static class Claude {
        private String apiKey;
        private String apiUrl = "https://api.anthropic.com/v1/messages";
        private String model = "claude-sonnet-4-20250514";
        private String apiVersion = "2023-06-01";
        private int maxTokens = 1024;
        private int maxRetries = 8;
        private long minIntervalMs = 400;

        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getApiUrl() { return apiUrl; }
        public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public String getApiVersion() { return apiVersion; }
        public void setApiVersion(String apiVersion) { this.apiVersion = apiVersion; }
        public int getMaxTokens() { return maxTokens; }
        public void setMaxTokens(int maxTokens) { this.maxTokens = maxTokens; }
        public int getMaxRetries() { return maxRetries; }
        public void setMaxRetries(int maxRetries) { this.maxRetries = maxRetries; }
        public long getMinIntervalMs() { return minIntervalMs; }
        public void setMinIntervalMs(long minIntervalMs) { this.minIntervalMs = minIntervalMs; }
    }

    public Mathpix getMathpix() { return mathpix; }
    public void setMathpix(Mathpix mathpix) { this.mathpix = mathpix; }

    public OpenAi getOpenai() { return openai; }
    public void setOpenai(OpenAi openai) { this.openai = openai; }

    public Gemini getGemini() { return gemini; }
    public void setGemini(Gemini gemini) { this.gemini = gemini != null ? gemini : new Gemini(); }

    public Claude getClaude() { return claude; }
    public void setClaude(Claude claude) { this.claude = claude != null ? claude : new Claude(); }

    private String url;
    private String username;
    private String password;

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url != null ? url.trim() : null;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username != null ? username.trim() : null;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password != null ? password.trim() : null;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getBaseDIR() {
        return baseDIR;
    }

    public void setBaseDIR(String baseDIR) {
        this.baseDIR = baseDIR;
    }
}
