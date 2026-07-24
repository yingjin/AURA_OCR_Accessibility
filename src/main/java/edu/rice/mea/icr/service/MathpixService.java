package edu.rice.mea.icr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class MathpixService {

    private static final Logger log = LoggerFactory.getLogger(MathpixService.class);

    /** Sibling of {@code layoutJson/}: Mathpix-generated Word documents (*.docx). */
    public static final String MATHPIX_DOCS_DIR = "mathpixDocs";

    private final DocIntelligenceProperties properties;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;

    // Simple polling configuration; can be externalized later if needed.
    private static final int MAX_POLL_ATTEMPTS = 60; // ~2 minutes at 2s interval
    private static final long POLL_INTERVAL_MILLIS = 2_000L;

    public MathpixService(DocIntelligenceProperties properties, ObjectMapper objectMapper) {
        this.properties = Objects.requireNonNull(properties, "DocIntelligenceProperties must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "ObjectMapper must not be null");
        this.restTemplate = new RestTemplate();
    }

    /**
     * Process one or more pages in a PDF with Mathpix.
     *
     * @param pdfFile       PDF to process
     * @param pageSpecs     list of page identifiers, e.g. "3" or "5-7" (whitespace is ignored).
     *                      If null or empty, the entire PDF is processed (all pages).
     * @param layoutJsonDir directory where *.mathpix.json files will be written
     * @return list of generated JSON files (one per page spec, or one "all" file if pageSpecs is empty)
     */
    public List<File> processPdfPages(File pdfFile, List<String> pageSpecs, Path layoutJsonDir) {
        Objects.requireNonNull(pdfFile, "pdfFile must not be null");
        Objects.requireNonNull(layoutJsonDir, "layoutJsonDir must not be null");

        validateConfiguration();

        try {
            Files.createDirectories(layoutJsonDir);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to create layoutJson directory: " + layoutJsonDir, e);
        }

        List<File> results = new ArrayList<>();

        // If no page specs are provided, process the entire PDF as a single job (all pages).
        if (pageSpecs == null || pageSpecs.isEmpty()) {
            int numPages = countPdfPages(pdfFile);
            if (numPages <= 0) {
                throw new IllegalStateException("Could not determine PDF page count (numPages=" + numPages + ")");
            }

            // Mathpix v3 may require explicit page ranges; submit as 1-N.
            String pageRange = "1-" + numPages;
            log.info("Submitting PDF {} to Mathpix for all pages ({} pages, page_ranges={})",
                    pdfFile.getName(), numPages, pageRange);
            File result = processSinglePageSpec(pdfFile, pageRange, "all", layoutJsonDir);
            results.add(result);
            return results;
        }

        for (String rawSpec : pageSpecs) {
            if (rawSpec == null || rawSpec.trim().isEmpty()) {
                continue;
            }
            String normalizedSpec = rawSpec.replaceAll("\\s+", "");
            log.info("Submitting PDF {} to Mathpix for pages '{}'", pdfFile.getName(), normalizedSpec);
            File result = processSinglePageSpec(pdfFile, normalizedSpec, normalizedSpec, layoutJsonDir);
            results.add(result);
        }

        return results;
    }

    /**
     * Runs Mathpix on the given PDF page range and returns the raw {@code lines.json} body (no file written).
     * Used to refine formula LaTeX in Azure layout JSON before searchable PDF generation.
     *
     * @param pdfFile  source PDF
     * @param pageSpec single page (e.g. {@code "3"}) or range (e.g. {@code "1-3"}), passed to Mathpix {@code page_ranges}
     */
    public String fetchLinesJsonForPdfPages(File pdfFile, String pageSpec) {
        Objects.requireNonNull(pdfFile, "pdfFile must not be null");
        validateConfiguration();
        String spec = pageSpec != null ? pageSpec.replaceAll("\\s+", "").trim() : "";
        if (spec.isEmpty()) {
            throw new IllegalArgumentException("pageSpec must not be empty");
        }
        String pdfId = submitPdf(pdfFile, spec);
        waitForCompletion(pdfId);
        return fetchLinesJson(pdfId);
    }

    private void validateConfiguration() {
        DocIntelligenceProperties.Mathpix mathpix = properties.getMathpix();
        if (mathpix == null || mathpix.getApiKey() == null || mathpix.getApiKey().isEmpty()) {
            throw new IllegalStateException("Mathpix API key (doci.mathpix.api_key) is not configured");
        }
    }

    /** True if Mathpix API key is set (used to decide whether to merge formulas into layout JSON). */
    public boolean isMathpixConfigured() {
        try {
            validateConfiguration();
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private File processSinglePageSpec(File pdfFile, String mathpixPageSpec, String filenameSuffix, Path layoutJsonDir) {
        String pdfId = submitPdf(pdfFile, mathpixPageSpec);
        waitForCompletion(pdfId);
        String json = fetchLinesJson(pdfId);
        File jsonFile = writeResultFile(pdfFile, filenameSuffix, layoutJsonDir, json);
        try {
            writeDocxResultFile(pdfFile, filenameSuffix, layoutJsonDir, pdfId);
        } catch (Exception docxEx) {
            log.warn("Mathpix DOCX download failed for {} pages '{}': {}", pdfFile.getName(), mathpixPageSpec, docxEx.getMessage());
        }
        return jsonFile;
    }

    private void writeDocxResultFile(File pdfFile, String filenameSuffix, Path layoutJsonDir, String pdfId) throws IOException {
        String baseName = stripExtension(pdfFile.getName());
        String fileName = baseName + "_" + filenameSuffix + ".docx";
        Path docsDir = resolveMathpixDocsDir(layoutJsonDir);
        Files.createDirectories(docsDir);
        Path targetPath = docsDir.resolve(fileName);

        String docxUrl = properties.getMathpix().getApiPdfUrl() + "/" + pdfId + ".docx";
        HttpEntity<Void> requestEntity = new HttpEntity<>(buildAuthHeaders());

        ResponseEntity<byte[]> response = restTemplate.exchange(docxUrl, HttpMethod.GET, requestEntity, byte[].class);
        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new IllegalStateException("Failed to fetch Mathpix DOCX for pdf_id " + pdfId + ": HTTP " + response.getStatusCode());
        }

        byte[] bytes = response.getBody();
        Files.write(targetPath, bytes);
        log.info("Saved Mathpix DOCX for '{}' pages '{}' to {}", pdfFile.getName(), filenameSuffix, targetPath);
    }

    /**
     * Resolves {@code mathpixDocs/} next to the working tree root that holds {@code layoutJson/}
     * or {@code formulaCrops/} (both are siblings under the user/project directory).
     */
    public static Path resolveMathpixDocsDir(Path layoutOrCropsDir) {
        if (layoutOrCropsDir == null) {
            throw new IllegalArgumentException("layoutOrCropsDir must not be null");
        }
        Path parent = layoutOrCropsDir.getParent();
        if (parent == null) {
            return layoutOrCropsDir.resolve(MATHPIX_DOCS_DIR);
        }
        return parent.resolve(MATHPIX_DOCS_DIR);
    }

    private String submitPdf(File pdfFile, String pageSpec) {
        DocIntelligenceProperties.Mathpix mathpix = properties.getMathpix();
        String apiUrl = mathpix.getApiPdfUrl();

        String optionsJson;
        try {
            Map<String, Object> options = new HashMap<>();
            if (pageSpec != null && !pageSpec.isEmpty()) {
                options.put("page_ranges", pageSpec);
            }
            // Match Mathpix PDF API: geometry for layout/IoU merge; LaTeX in lines.json
            Map<String, Object> dataOptions = new HashMap<>();
            dataOptions.put("include_latex", Boolean.TRUE);
            dataOptions.put("include_geometry_data", Boolean.TRUE);
            options.put("data_options", dataOptions);
            // Ensure DOCX is generated for the same async job.
            Map<String, Object> conversionFormats = new HashMap<>();
            conversionFormats.put("docx", Boolean.TRUE);
            options.put("conversion_formats", conversionFormats);
            optionsJson = objectMapper.writeValueAsString(options);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize Mathpix options_json", e);
        }

        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new FileSystemResource(pdfFile));
        body.add("options_json", optionsJson);

        HttpHeaders headers = buildAuthHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);

        HttpEntity<MultiValueMap<String, Object>> requestEntity = new HttpEntity<>(body, headers);

        ResponseEntity<Map> response = restTemplate.postForEntity(apiUrl, requestEntity, Map.class);
        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new IllegalStateException("Mathpix PDF submit failed: HTTP " + response.getStatusCode());
        }

        Map<?, ?> responseBody = response.getBody();
        Object pdfIdObj = responseBody.get("pdf_id");
        if (pdfIdObj == null) {
            log.error("Mathpix PDF submit: expected pdf_id; base URL must be {} (not /v3/text). Response keys: {}, body={}",
                    "https://api.mathpix.com/v3/pdf",
                    responseBody.keySet(),
                    responseBody);
            throw new IllegalStateException(
                    "Mathpix response does not contain pdf_id. Use doci.mathpix.api_pdf_url=https://api.mathpix.com/v3/pdf for PDF uploads (not /v3/text). Response: " + responseBody);
        }

        String pdfId = pdfIdObj.toString();
        log.info("Mathpix submission accepted. pdf_id={} for pages '{}'", pdfId, pageSpec);
        return pdfId;
    }

    private void waitForCompletion(String pdfId) {
        DocIntelligenceProperties.Mathpix mathpix = properties.getMathpix();
        String statusUrl = mathpix.getApiPdfUrl() + "/" + pdfId;

        HttpEntity<Void> requestEntity = new HttpEntity<>(buildAuthHeaders());

        for (int attempt = 1; attempt <= MAX_POLL_ATTEMPTS; attempt++) {
            ResponseEntity<Map> response = restTemplate.exchange(statusUrl, HttpMethod.GET, requestEntity, Map.class);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                throw new IllegalStateException("Mathpix status check failed: HTTP " + response.getStatusCode());
            }

            Map responseBody = response.getBody();
            Object statusObj = responseBody.get("status");
            String status = statusObj != null ? statusObj.toString() : null;

            log.debug("Mathpix status for pdf_id {} on attempt {}: {}", pdfId, attempt, status);

            if ("completed".equalsIgnoreCase(status)) {
                return;
            }
            if ("error".equalsIgnoreCase(status) || "failed".equalsIgnoreCase(status)) {
                throw new IllegalStateException(
                        "Mathpix processing failed for pdf_id " + pdfId + " with status=" + status + " response=" + responseBody);
            }

            try {
                Thread.sleep(POLL_INTERVAL_MILLIS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for Mathpix result for pdf_id " + pdfId, ie);
            }
        }

        throw new IllegalStateException("Timed out waiting for Mathpix to complete for pdf_id " + pdfId);
    }

    /**
     * Submits {@code pdfFile} to Mathpix, waits for completion, then returns the full
     * {@code .json} output (Mathpix process_document result).  This format includes both
     * LaTeX and spoken-form ({@code text}) descriptions for each formula element, which
     * are used as alternate descriptions for PDF/UA-2 Formula structure elements.
     *
     * @param pdfFile   source PDF to process
     * @param pageSpec  single page or range (e.g. {@code "3"} or {@code "1-5"})
     */
    public String fetchProcessDocumentJsonForPdfPages(File pdfFile, String pageSpec) {
        Objects.requireNonNull(pdfFile, "pdfFile must not be null");
        validateConfiguration();
        String spec = pageSpec != null ? pageSpec.replaceAll("\\s+", "").trim() : "";
        if (spec.isEmpty()) {
            throw new IllegalArgumentException("pageSpec must not be empty");
        }
        String pdfId = submitPdf(pdfFile, spec);
        waitForCompletion(pdfId);
        return fetchProcessDocumentJson(pdfId);
    }

    private String fetchProcessDocumentJson(String pdfId) {
        String jsonUrl = properties.getMathpix().getApiPdfUrl() + "/" + pdfId + ".json";
        HttpEntity<Void> requestEntity = new HttpEntity<>(buildAuthHeaders());
        ResponseEntity<String> response = restTemplate.exchange(jsonUrl, HttpMethod.GET, requestEntity, String.class);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new IllegalStateException("Failed to fetch Mathpix process_document JSON for pdf_id " + pdfId +
                    ": HTTP " + response.getStatusCode());
        }
        return response.getBody();
    }

    private String fetchLinesJson(String pdfId) {
        DocIntelligenceProperties.Mathpix mathpix = properties.getMathpix();
        String linesUrl = mathpix.getApiPdfUrl() + "/" + pdfId + ".lines.json";

        HttpEntity<Void> requestEntity = new HttpEntity<>(buildAuthHeaders());

        ResponseEntity<String> response = restTemplate.exchange(linesUrl, HttpMethod.GET, requestEntity, String.class);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new IllegalStateException("Failed to fetch Mathpix lines.json for pdf_id " + pdfId +
                    ": HTTP " + response.getStatusCode());
        }

        return response.getBody();
    }

    private File writeResultFile(File pdfFile, String pageSpec, Path layoutJsonDir, String jsonContent) {
        String baseName = stripExtension(pdfFile.getName());
        String suffix = (pageSpec == null || pageSpec.isEmpty()) ? "all" : pageSpec;
        String fileName = baseName + "_" + suffix + ".mathpix.json";

        Path targetPath = layoutJsonDir.resolve(fileName);
        File targetFile = targetPath.toFile();

        try (Writer writer = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(targetFile), StandardCharsets.UTF_8))) {
            writer.write(jsonContent != null ? jsonContent : "");
        } catch (Exception e) {
            throw new IllegalStateException("Failed to write Mathpix JSON result to " + targetPath, e);
        }

        log.info("Wrote Mathpix JSON for {} pages '{}' to {}", pdfFile.getName(), pageSpec, targetPath);
        return targetFile;
    }

    private HttpHeaders buildAuthHeaders() {
        DocIntelligenceProperties.Mathpix mathpix = properties.getMathpix();

        HttpHeaders headers = new HttpHeaders();
        String apiKey = mathpix.getApiKey();
        String appId = mathpix.getAppId();

        // Mathpix typically expects either app_id + app_key or just app_key.
        if (appId != null && !appId.isEmpty()) {
            headers.set("app_id", appId);
        }
        headers.set("app_key", apiKey);

        return headers;
    }

    private String stripExtension(String fileName) {
        int dotIdx = fileName.lastIndexOf('.');
        if (dotIdx <= 0) {
            return fileName;
        }
        return fileName.substring(0, dotIdx);
    }

    private int countPdfPages(File pdfFile) {
        try (PDDocument doc = PDDocument.load(pdfFile)) {
            return doc.getNumberOfPages();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to count PDF pages for " + pdfFile.getAbsolutePath(), e);
        }
    }
}

