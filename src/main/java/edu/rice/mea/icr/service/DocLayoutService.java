package edu.rice.mea.icr.service;

import com.azure.ai.documentintelligence.DocumentIntelligenceClient;
import com.azure.ai.documentintelligence.DocumentIntelligenceClientBuilder;
import com.azure.ai.documentintelligence.models.AnalyzeDocumentOptions;
import com.azure.ai.documentintelligence.models.AnalyzeOperationDetails;
import com.azure.ai.documentintelligence.models.AnalyzeResult;
import com.azure.ai.documentintelligence.models.DocumentAnalysisFeature;
import com.azure.core.credential.AzureKeyCredential;
import com.azure.core.util.BinaryData;
import com.azure.core.util.polling.SyncPoller;
import edu.rice.mea.icr.auth.UserAuthRepository;
import edu.rice.mea.icr.pdfDoc.ExtractFormulaCropsFromLayoutJson;
import edu.rice.mea.icr.vision.DocIntelligence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Uses Azure Document Intelligence prebuilt-layout model to analyze documents
 * (text, tables, formulas, structure) and writes results to JSON files.
 * Input/output strategy mirrors DocService: project folder under baseDir, output under layoutJson/.
 */
@Service
public class DocLayoutService {

    private static final Logger logger = LoggerFactory.getLogger(DocLayoutService.class);
    private static final String LAYOUT_MODEL_ID = "prebuilt-layout";
    private static final String LAYOUT_JSON_DIR = "layoutJson";

    private final String key;
    private final String endpoint;
    private final String baseDir;
    private final UsageLogService usageLogService;
    private final UserAuthRepository userAuthRepository;
    private final LayoutJsonMathpixMergeService layoutJsonMathpixMergeService;
    private final LayoutJsonChunkedAnalyzer chunkedAnalyzer;

    @Autowired
    public DocLayoutService(
            DocIntelligenceProperties docIntelligenceProperties,
            UsageLogService usageLogService,
            UserAuthRepository userAuthRepository,
            LayoutJsonMathpixMergeService layoutJsonMathpixMergeService,
            LayoutJsonChunkedAnalyzer chunkedAnalyzer
    ) {
        this.key = docIntelligenceProperties.getKey();
        this.endpoint = docIntelligenceProperties.getEndpoint();
        this.baseDir = docIntelligenceProperties.getBaseDIR();
        this.usageLogService = usageLogService;
        this.userAuthRepository = userAuthRepository;
        this.layoutJsonMathpixMergeService = layoutJsonMathpixMergeService;
        this.chunkedAnalyzer = chunkedAnalyzer;
    }

    /**
     * Get the user-specific directory path: baseDir/username/
     */
    private String getUserDir(Integer userId) {
        String username = userAuthRepository.findUsernameByUserId(userId);
        if (username == null) {
            throw new IllegalArgumentException("User not found for userId: " + userId);
        }
        return edu.rice.mea.icr.auth.UsernameRules.resolveUserDir(baseDir, username)
                .toString() + File.separator;
    }

    /**
     * Optionally enables Azure Document Intelligence formula extraction on layout analyze.
     * When {@code enableFormulas} is false, no special features are requested (formulas off).
     */
    static void applyLayoutFeatures(AnalyzeDocumentOptions options, boolean enableFormulas) {
        if (options == null) return;
        if (enableFormulas) {
            options.setDocumentAnalysisFeatures(Arrays.asList(DocumentAnalysisFeature.FORMULAS));
        }
    }

    /**
     * Sidecar marker written next to a layout JSON that was produced with Azure
     * {@link DocumentAnalysisFeature#FORMULAS}. Distinguishes "analyzed with the
     * formulas feature but this doc has no math" from "old cache from a
     * formulas-off run" (which yields tagged PDFs with no Formula tags).
     */
    public static File formulasFeatureMarker(File layoutJsonFile) {
        if (layoutJsonFile == null) return null;
        return new File(layoutJsonFile.getPath() + ".formulas-enabled");
    }

    public static void markFormulasFeatureEnabled(File layoutJsonFile) {
        File marker = formulasFeatureMarker(layoutJsonFile);
        if (marker == null) return;
        try {
            if (!marker.exists()) {
                Files.writeString(marker.toPath(), "formulas\n");
            }
        } catch (IOException e) {
            LoggerFactory.getLogger(DocLayoutService.class)
                    .warn("Could not write formulas feature marker {}: {}", marker, e.getMessage());
        }
    }

    public static boolean wasProducedWithFormulasFeature(File layoutJsonFile) {
        File marker = formulasFeatureMarker(layoutJsonFile);
        if (marker != null && marker.isFile()) return true;
        // Upgrade path: older caches that already contain formula regions were
        // produced with FORMULAS even though no marker file exists yet.
        if (layoutJsonHasAnyFormulaRegions(layoutJsonFile)) {
            markFormulasFeatureEnabled(layoutJsonFile);
            return true;
        }
        return false;
    }

    /** True if the layout JSON contains at least one formula region (page or doc level). */
    public static boolean layoutJsonHasAnyFormulaRegions(File layoutJsonFile) {
        if (layoutJsonFile == null || !layoutJsonFile.isFile() || layoutJsonFile.length() == 0) return false;
        try {
            String text = Files.readString(layoutJsonFile.toPath());
            // Fast path: Azure emits "formulas":[ with at least one object.
            int idx = 0;
            while ((idx = text.indexOf("\"formulas\"", idx)) >= 0) {
                int colon = text.indexOf(':', idx + 10);
                if (colon < 0) break;
                int i = colon + 1;
                while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
                if (i < text.length() && text.charAt(i) == '[') {
                    int j = i + 1;
                    while (j < text.length() && Character.isWhitespace(text.charAt(j))) j++;
                    if (j < text.length() && text.charAt(j) == '{') return true;
                }
                idx = i;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** Deletes layout JSON and its formulas-feature marker if present. */
    public static void deleteLayoutJsonAndMarker(File layoutJsonFile) {
        if (layoutJsonFile == null) return;
        if (layoutJsonFile.isFile() && !layoutJsonFile.delete()) {
            LoggerFactory.getLogger(DocLayoutService.class)
                    .warn("Could not delete layout JSON {}", layoutJsonFile.getAbsolutePath());
        }
        File marker = formulasFeatureMarker(layoutJsonFile);
        if (marker != null && marker.isFile() && !marker.delete()) {
            LoggerFactory.getLogger(DocLayoutService.class)
                    .warn("Could not delete formulas marker {}", marker.getAbsolutePath());
        }
    }

    /**
     * Analyzes all documents in the project folder with the layout model and writes
     * each result to a JSON file under username/projectname/layoutJson/. Skips files that already have layout JSON.
     */
    public String getLayoutJson(String projectName, Integer userId) throws IOException {
        return getLayoutJson(projectName, userId, false);
    }

    public String getLayoutJson(String projectName, Integer userId, boolean enableFormulas) throws IOException {
        if (baseDir == null || baseDir.isEmpty()) {
            throw new IllegalStateException("doci.baseDIR is not configured in application.properties");
        }
        // Use username/projects/projectname/ structure
        String userDir = getUserDir(userId);
        String projectPath = userDir + "projects" + File.separator + projectName.replace("..", "").trim();
        File projectDir = new File(projectPath);
        if (!projectDir.exists() || !projectDir.isDirectory()) {
            throw new IllegalArgumentException("Project folder does not exist: " + projectPath);
        }

        String layoutJsonDir = projectPath + File.separator + LAYOUT_JSON_DIR + File.separator;
        File layoutDir = new File(layoutJsonDir);
        if (!layoutDir.isDirectory()) {
            layoutDir.mkdirs();
        }

        Map<String, Integer> existingLayoutMap = new HashMap<>();
        if (layoutDir.exists() && layoutDir.isDirectory()) {
            List<File> existing = loadLayoutJsonFiles(layoutJsonDir);
            for (int i = 0; i < existing.size(); i++) {
                existingLayoutMap.put(existing.get(i).getName(), i);
            }
        }

        List<File> files = DocIntelligence.LoadProjectFiles(projectPath);
        StringBuffer returnMessage = new StringBuffer();
        List<CompletableFuture<String>> tasks = new ArrayList<>();

        for (File file : files) {
            String fileName = file.getName();
            String layoutJsonFileName = fileName + ".json";
            if (existingLayoutMap.containsKey(layoutJsonFileName)) {
                returnMessage.append("Skip ").append(fileName).append(". Layout JSON already exists.");
                continue;
            }

            Path filePath = file.toPath();
            BinaryData documentData = BinaryData.fromFile(filePath, (int) file.length());
            AnalyzeDocumentOptions options = new AnalyzeDocumentOptions(documentData);
            applyLayoutFeatures(options, enableFormulas);

            final String outPath = layoutJsonDir + layoutJsonFileName;
            final long filesize = file.length();
            CompletableFuture<String> task = CompletableFuture.supplyAsync(() -> {
                try {
                    DocumentIntelligenceClient client = new DocumentIntelligenceClientBuilder()
                            .credential(new AzureKeyCredential(key))
                            .endpoint(endpoint)
                            .httpClient(AzureClients.longTimeoutHttpClient())
                            .buildClient();
                    SyncPoller<AnalyzeOperationDetails, AnalyzeResult> poller =
                            client.beginAnalyzeDocument(LAYOUT_MODEL_ID, options);
                    AnalyzeResult analyzeResult = poller.getFinalResult();
                    try (FileOutputStream os = new FileOutputStream(outPath)) {
                        analyzeResult.toJson(os);
                    }
                    if (enableFormulas) {
                        markFormulasFeatureEnabled(new File(outPath));
                    }
                    // Log successful processing
                    usageLogService.logUsage(userId, fileName, "completed", filesize, projectName, "getLayoutJson");
                    return "Processed " + fileName;
                } catch (Exception e) {
                    // Log failed processing
                    usageLogService.logUsage(userId, fileName, "failed", filesize, projectName, "getLayoutJson");
                    return "Failed " + fileName + ": " + e.getMessage();
                }
            });
            tasks.add(task);
        }

        if (!tasks.isEmpty()) {
            CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).join();
            for (CompletableFuture<String> t : tasks) {
                returnMessage.append(t.join());
            }
        }
        return returnMessage.toString();
    }

    /**
     * Returns the layout JSON file for an <b>uploaded</b> file (no project).
     * Uses {@code baseDir/username/layoutJson/} — no "projects" folder.
     * If the JSON already exists it is returned; otherwise Azure layout is called and saved there.
     *
     * @param sourceFile Original PDF or image file (under user dir or temp)
     * @param userId     User ID
     * @return the layout JSON file (existing or newly created), or null if fetch failed
     */
    public File getOrCreateLayoutJsonForUploadedFile(File sourceFile, Integer userId) throws IOException {
        return getOrCreateLayoutJsonForUploadedFile(sourceFile, userId, false);
    }

    public File getOrCreateLayoutJsonForUploadedFile(File sourceFile, Integer userId, boolean enableFormulas) throws IOException {
        String userDir = getUserDir(userId);
        String layoutJsonDirPath = userDir + LAYOUT_JSON_DIR + File.separator;
        return getOrCreateLayoutJsonForFile(sourceFile, layoutJsonDirPath, null, userId, enableFormulas);
    }

    /**
     * Returns the layout JSON file for the given source file under the layoutJson directory.
     * If the file already exists (e.g. layoutJsonDir/sourceFile.getName().json), returns it.
     * Otherwise calls Azure Document Intelligence layout, saves the result there, and returns the file.
     * <ul>
     *   <li><b>Project-based:</b> {@code layoutJsonDirPath = projectPath/layoutJson/} (e.g. baseDir/username/projects/projectName/layoutJson/), pass projectName.</li>
     *   <li><b>Upload (no project):</b> use {@link #getOrCreateLayoutJsonForUploadedFile(File, Integer)} or pass {@code userDir + "layoutJson/"} and projectName=null.</li>
     * </ul>
     *
     * @param sourceFile       Original PDF or image file
     * @param layoutJsonDirPath Path to the layoutJson directory (projectPath/layoutJson/ or userDir/layoutJson/)
     * @param projectName     Project name for usage logging when fetching (null for upload)
     * @param userId          User ID
     * @return the layout JSON file (existing or newly created), or null if fetch failed
     */
    public File getOrCreateLayoutJsonForFile(File sourceFile, String layoutJsonDirPath, String projectName, Integer userId) throws IOException {
        return getOrCreateLayoutJsonForFile(sourceFile, layoutJsonDirPath, projectName, userId, false);
    }

    public File getOrCreateLayoutJsonForFile(File sourceFile, String layoutJsonDirPath, String projectName, Integer userId,
                                             boolean enableFormulas) throws IOException {
        logger.info("getOrCreateLayoutJsonForFile: sourceFile={}, layoutJsonDirPath={}", sourceFile != null ? sourceFile.getAbsolutePath() : null, layoutJsonDirPath);
        if (sourceFile == null || !sourceFile.exists()) {
            logger.warn("getOrCreateLayoutJsonForFile: sourceFile is null or does not exist");
            return null;
        }
        // Resolve to absolute path so we always read/write the same location
        File layoutDir = new File(layoutJsonDirPath).getAbsoluteFile();
        if (!layoutDir.exists()) {
            if (!layoutDir.mkdirs()) {
                logger.error("getOrCreateLayoutJsonForFile: could not create layoutJson directory: {}", layoutDir.getAbsolutePath());
                return null;
            }
        }
        if (!layoutDir.isDirectory()) {
            logger.error("getOrCreateLayoutJsonForFile: layout path is not a directory: {}", layoutDir.getAbsolutePath());
            return null;
        }
        File layoutFile = new File(layoutDir, sourceFile.getName() + ".json").getAbsoluteFile();
        if (layoutFile.exists()) {
            // Stale cache: layout produced without FORMULAS cannot emit Formula tags.
            if (enableFormulas && !wasProducedWithFormulasFeature(layoutFile)) {
                logger.info("getOrCreateLayoutJsonForFile: enableFormulas=true but {} has no formulas-feature marker — regenerating from Azure",
                        layoutFile.getName());
                deleteLayoutJsonAndMarker(layoutFile);
            } else {
                logger.info("getOrCreateLayoutJsonForFile: using existing layout JSON at {}", layoutFile.getAbsolutePath());
                return layoutFile;
            }
        }
        logger.info("getOrCreateLayoutJsonForFile: fetching layout from Azure and saving to {}", layoutFile.getAbsolutePath());
        String fileName = sourceFile.getName();
        long filesize = sourceFile.length();
        try {
            // Route large PDFs through the chunked analyzer.  A single Azure analyze
            // call on a 600+-page scanned PDF routinely trips even a 30-minute HTTP
            // response timeout; split-then-merge keeps each upload small.
            if (fileName.toLowerCase().endsWith(".pdf")) {
                int pageCount;
                try {
                    pageCount = LayoutJsonChunkedAnalyzer.countPages(sourceFile);
                } catch (Exception pcEx) {
                    logger.warn("getOrCreateLayoutJsonForFile: page count failed for {}; using single-call path: {}",
                            fileName, pcEx.getMessage());
                    pageCount = -1;
                }
                if (LayoutJsonChunkedAnalyzer.shouldUseChunkedPath(sourceFile, pageCount)) {
                    int pagesPerChunk = LayoutJsonChunkedAnalyzer.pagesPerChunkFor(sourceFile, pageCount);
                    logger.info("getOrCreateLayoutJsonForFile: {} has {} pages, {} bytes; using chunked analyzer ({} pages/chunk)",
                            fileName, pageCount, filesize, pagesPerChunk);
                    chunkedAnalyzer.analyzeAndMerge(sourceFile, layoutFile, pagesPerChunk, enableFormulas);
                    if (enableFormulas) markFormulasFeatureEnabled(layoutFile);
                    usageLogService.logUsage(userId, fileName, "completed", filesize, projectName, "getLayoutJson");
                    return layoutFile;
                }
            }

            BinaryData documentData = BinaryData.fromFile(sourceFile.toPath(), (int) filesize);
            AnalyzeDocumentOptions options = new AnalyzeDocumentOptions(documentData);
            applyLayoutFeatures(options, enableFormulas);

            DocumentIntelligenceClient client = new DocumentIntelligenceClientBuilder()
                    .credential(new AzureKeyCredential(key))
                    .endpoint(endpoint)
                    .httpClient(AzureClients.longTimeoutHttpClient())
                    .buildClient();
            SyncPoller<AnalyzeOperationDetails, AnalyzeResult> poller =
                    client.beginAnalyzeDocument(LAYOUT_MODEL_ID, options);
            AnalyzeResult analyzeResult = poller.getFinalResult();
            try (FileOutputStream os = new FileOutputStream(layoutFile)) {
                analyzeResult.toJson(os);
            }
            if (enableFormulas) markFormulasFeatureEnabled(layoutFile);
            logger.info("getOrCreateLayoutJsonForFile: saved layout JSON to {}", layoutFile.getAbsolutePath());
            usageLogService.logUsage(userId, fileName, "completed", filesize, projectName, "getLayoutJson");
            return layoutFile;
        } catch (Exception e) {
            logger.warn("getOrCreateLayoutJsonForFile: failed to fetch/save layout for {}: {}", fileName, e.getMessage(), e);
            usageLogService.logUsage(userId, fileName, "failed", filesize, projectName, "getLayoutJson");
            return null;
        }
    }

    /**
     * Processes multiple uploaded files and generates layout JSON for each.
     * Saves original files under username/ and results under username/layoutJson/.
     */
    public Map<String, Object> getLayoutJsonFromUpload(MultipartFile[] files, Integer userId) throws IOException {
        return getLayoutJsonFromUpload(files, userId, false);
    }

    public Map<String, Object> getLayoutJsonFromUpload(MultipartFile[] files, Integer userId, boolean enableFormulas) throws IOException {
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("No files provided");
        }
        String userDir = getUserDir(userId);
        String userLayoutJsonDir = userDir + LAYOUT_JSON_DIR + File.separator;
        File layoutDir = new File(userLayoutJsonDir);
        if (!layoutDir.exists()) {
            layoutDir.mkdirs();
        }

        DocumentIntelligenceClient client = new DocumentIntelligenceClientBuilder()
                .credential(new AzureKeyCredential(key))
                .endpoint(endpoint)
                .httpClient(AzureClients.longTimeoutHttpClient())
                .buildClient();

        List<Map<String, String>> results = new ArrayList<>();
        for (MultipartFile file : files) {
            if (file.isEmpty()) continue;
            String originalFileName = file.getOriginalFilename();
            if (originalFileName == null || originalFileName.isEmpty()) continue;

            String outputFileName = originalFileName + ".json";
            long filesize = file.getSize();
            Map<String, String> result = new LinkedHashMap<>();
            result.put("originalName", originalFileName);
            result.put("fileName", outputFileName);

            try {
                byte[] bytes = file.getBytes();
                BinaryData documentData = BinaryData.fromBytes(bytes);
                AnalyzeDocumentOptions options = new AnalyzeDocumentOptions(documentData);
                applyLayoutFeatures(options, enableFormulas);

                SyncPoller<AnalyzeOperationDetails, AnalyzeResult> poller =
                        client.beginAnalyzeDocument(LAYOUT_MODEL_ID, options);
                AnalyzeResult analyzeResult = poller.getFinalResult();

                String outputPath = userLayoutJsonDir + outputFileName;
                try (FileOutputStream os = new FileOutputStream(outputPath)) {
                    analyzeResult.toJson(os);
                }
                if (enableFormulas) {
                    markFormulasFeatureEnabled(new File(outputPath));
                }
                result.put("filePath", outputPath);
                usageLogService.logUsage(userId, originalFileName, "completed", filesize, null, "getLayoutJson");
            } catch (Exception e) {
                result.put("error", "Failed: " + e.getMessage());
                usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "getLayoutJson");
            }
            results.add(result);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("files", results);
        return response;
    }

    /**
     * Enhances Azure layout JSON with Mathpix formulas and writes a new JSON file in layoutJson/.
     *
     * <p>Unlike {@link LayoutJsonMathpixMergeService#enhanceLayoutJsonWithMathpixIfPossible(File, File, File)},
     * this method does <b>not</b> overwrite the original Azure layout JSON file. It copies the base layout JSON
     * to a new filename with a suffix and writes the enhanced content there.</p>
     *
     * @param projectName project under user/projects/
     * @param userId user id
     */
    public Map<String, Object> enhanceLayoutJsonWithMathpixIfPossible(String projectName, Integer userId) throws IOException {
        return enhanceLayoutJsonWithMathpixIfPossible(projectName, userId, false);
    }

    public Map<String, Object> enhanceLayoutJsonWithMathpixIfPossible(String projectName, Integer userId, boolean forceRefresh) throws IOException {
        if (projectName == null || projectName.isBlank()) {
            throw new IllegalArgumentException("Project name required");
        }
        String projectPath = getUserDir(userId) + "projects" + File.separator + projectName.replace("..", "").trim();
        File projectDir = new File(projectPath);
        if (!projectDir.isDirectory()) {
            throw new IllegalArgumentException("Project folder does not exist: " + projectPath);
        }
        File layoutDir = new File(projectPath + File.separator + LAYOUT_JSON_DIR + File.separator);
        if (!layoutDir.isDirectory()) {
            layoutDir.mkdirs();
        }

        List<File> sourceFiles = DocIntelligence.LoadProjectFiles(projectPath);
        if (sourceFiles == null) sourceFiles = new ArrayList<>();

        List<Map<String, String>> results = new ArrayList<>();
        for (File src : sourceFiles) {
            if (src == null || !src.isFile()) continue;
            Map<String, String> r = enhanceOneFile(src, layoutDir, projectName, userId, forceRefresh);
            if (r != null) results.add(r);
        }
        return Map.of("files", results);
    }

    /**
     * Upload flow: saves each uploaded file under username/, ensures layoutJson exists under username/layoutJson/,
     * then writes an enhanced JSON next to the Azure JSON with a suffix.
     */
    public Map<String, Object> enhanceLayoutJsonWithMathpixIfPossibleFromUpload(MultipartFile[] files, Integer userId) throws IOException {
        return enhanceLayoutJsonWithMathpixIfPossibleFromUpload(files, userId, false);
    }

    public Map<String, Object> enhanceLayoutJsonWithMathpixIfPossibleFromUpload(MultipartFile[] files, Integer userId, boolean forceRefresh) throws IOException {
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("No files provided");
        }
        String userDir = getUserDir(userId);
        String layoutJsonDirPath = userDir + LAYOUT_JSON_DIR + File.separator;
        File layoutDir = new File(layoutJsonDirPath);
        if (!layoutDir.isDirectory()) {
            layoutDir.mkdirs();
        }

        List<Map<String, String>> results = new ArrayList<>();
        for (MultipartFile mf : files) {
            if (mf == null || mf.isEmpty()) continue;
            String originalFileName = mf.getOriginalFilename();
            if (originalFileName == null || originalFileName.isBlank()) continue;

            Map<String, String> result = new LinkedHashMap<>();
            result.put("originalName", originalFileName);
            long filesize = mf.getSize();
            try {
                // Save uploaded file to user dir
                File src = new File(userDir + originalFileName);
                try (FileOutputStream fos = new FileOutputStream(src)) {
                    fos.write(mf.getBytes());
                }
                Map<String, String> r = enhanceOneFile(src, layoutDir, null, userId, forceRefresh);
                if (r != null) {
                    result.putAll(r);
                }
                usageLogService.logUsage(userId, originalFileName, "completed", filesize, null, "enhanceLayoutJsonWithMathpixIfPossible");
            } catch (Exception e) {
                result.put("error", "Failed: " + e.getMessage());
                usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "enhanceLayoutJsonWithMathpixIfPossible");
            }
            results.add(result);
        }
        return Map.of("files", results);
    }

    private Map<String, String> enhanceOneFile(File sourceFile, File layoutDir, String projectName, Integer userId, boolean forceRefresh) throws IOException {
        if (sourceFile == null || !sourceFile.isFile()) return null;

        Map<String, String> result = new LinkedHashMap<>();
        result.put("originalName", sourceFile.getName());

        // The crop-based formula merge requires an actual PDF next to the layoutJson/ folder.
        // (Azure layout JSON can be generated for images too, but formula crop generation assumes a PDF source.)
        if (!sourceFile.getName().toLowerCase().endsWith(".pdf")) {
            result.put("error", "Only PDF is supported for Mathpix-enhanced layout JSON (got: " + sourceFile.getName() + ")");
            return result;
        }

        if (forceRefresh) {
            clearCachedLayoutJsonForEnhance(sourceFile, layoutDir);
        }

        // Ensure base Azure layout JSON exists (Mathpix enhance always requests formulas).
        File layoutJsonFile = getOrCreateLayoutJsonForFile(
                sourceFile,
                layoutDir.getAbsolutePath() + File.separator,
                projectName,
                userId,
                true
        );
        if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
            result.put("error", "Could not create base layout JSON");
            return result;
        }
        result.put("azureLayoutJson", layoutJsonFile.getName());

        // Copy to enhanced output name in same layoutJson folder.
        File enhanced = new File(layoutDir, buildEnhancedLayoutJsonName(sourceFile.getName()));
        Files.copy(layoutJsonFile.toPath(), enhanced.toPath(), StandardCopyOption.REPLACE_EXISTING);

        // Merge formulas into the enhanced copy. Use crop-based merge for stable region-id mapping.
        layoutJsonMathpixMergeService.enhanceLayoutJsonWithMathpixViaFormulaCropsIfPossible(
                sourceFile,
                enhanced,
                layoutDir
        );

        result.put("fileName", enhanced.getName());
        result.put("filePath", enhanced.getAbsolutePath());
        // Mathpix intermediate JSON for formula crops is cached under formulaCrops/ as <cropPdfBase>_all.mathpix.json
        return result;
    }

    /**
     * Distinguish enhanced layout JSON from the Azure raw layout JSON (<source>.json).
     * Example: "doc.pdf" -> "doc.pdf.mathpix-layout.json"
     */
    private String buildEnhancedLayoutJsonName(String sourceFileName) {
        return sourceFileName + ".mathpix-layout.json";
    }

    /** Delete cached Azure/enhanced/Mathpix JSON and formula-crop intermediates so enhance runs from scratch. */
    private void clearCachedLayoutJsonForEnhance(File sourceFile, File layoutDir) throws IOException {
        if (sourceFile == null || layoutDir == null || !layoutDir.isDirectory()) return;
        String fileName = sourceFile.getName();
        deleteIfExists(new File(layoutDir, fileName + ".json"));
        deleteIfExists(DocLayoutService.formulasFeatureMarker(new File(layoutDir, fileName + ".json")));
        deleteIfExists(new File(layoutDir, buildEnhancedLayoutJsonName(fileName)));
        deleteIfExists(DocLayoutService.formulasFeatureMarker(new File(layoutDir, buildEnhancedLayoutJsonName(fileName))));
        File[] related = layoutDir.listFiles((d, n) -> n != null && n.startsWith(fileName));
        if (related != null) {
            for (File f : related) {
                deleteIfExists(f);
            }
        }
        File parentDir = layoutDir.getParentFile();
        if (parentDir != null && parentDir.isDirectory()) {
            String base = fileName;
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
            String cropPrefix = base + "_formula_";
            // New location: formulaCrops/
            File cropsDir = new File(parentDir, ExtractFormulaCropsFromLayoutJson.FORMULA_CROPS_DIR);
            deleteFilesWithPrefix(cropsDir, cropPrefix);
            // Legacy: crops previously written next to the source PDF
            deleteFilesWithPrefix(parentDir, cropPrefix);
            // Mathpix Word docs (source PDF and crop PDFs)
            File docsDir = new File(parentDir, MathpixService.MATHPIX_DOCS_DIR);
            deleteFilesWithPrefix(docsDir, base + "_");
            deleteFilesWithPrefix(docsDir, cropPrefix);
            // Legacy: docx previously written into layoutJson/
            deleteFilesWithPrefix(layoutDir, base + "_", ".docx");
            deleteFilesWithPrefix(layoutDir, cropPrefix, ".docx");
        }
    }

    private void deleteFilesWithPrefix(File dir, String prefix) throws IOException {
        deleteFilesWithPrefix(dir, prefix, null);
    }

    private void deleteFilesWithPrefix(File dir, String prefix, String requiredSuffix) throws IOException {
        if (dir == null || !dir.isDirectory() || prefix == null) return;
        File[] files = dir.listFiles((d, n) -> {
            if (n == null || !n.startsWith(prefix)) return false;
            return requiredSuffix == null || n.toLowerCase().endsWith(requiredSuffix.toLowerCase());
        });
        if (files == null) return;
        for (File f : files) {
            deleteIfExists(f);
        }
    }

    private void deleteIfExists(File file) throws IOException {
        if (file != null && file.isFile() && !file.delete()) {
            logger.warn("clearCachedLayoutJsonForEnhance: could not delete {}", file.getAbsolutePath());
        }
    }

    private List<File> loadLayoutJsonFiles(String layoutJsonPath) throws IOException {
        List<File> allFiles = new ArrayList<>();
        Path path = Paths.get(layoutJsonPath).toAbsolutePath().normalize();
        if (!Files.exists(path) || !Files.isDirectory(path)) {
            return allFiles;
        }
        List<Path> filePaths = Files.walk(path, 1)
                .filter(p -> !Files.isDirectory(p))
                .filter(p -> !p.equals(path))
                .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".json"))
                .map(path::relativize)
                .collect(Collectors.toList());
        for (Path fp : filePaths) {
            allFiles.add(new File(path + "/" + fp.toString()));
        }
        return allFiles;
    }
}
