package edu.rice.mea.icr.service;

import com.azure.ai.documentintelligence.DocumentIntelligenceAsyncClient;
import com.azure.ai.documentintelligence.DocumentIntelligenceClient;
import com.azure.ai.documentintelligence.DocumentIntelligenceClientBuilder;
import com.azure.ai.documentintelligence.models.AnalyzeDocumentOptions;
import com.azure.ai.documentintelligence.models.AnalyzeOperationDetails;
import com.azure.ai.documentintelligence.models.AnalyzeOutputFormat;
import com.azure.ai.documentintelligence.models.AnalyzeResult;
import com.azure.ai.documentintelligence.models.DocumentAnalysisFeature;
import com.azure.core.credential.AzureKeyCredential;
import com.azure.core.util.BinaryData;
import com.azure.core.util.polling.PollResponse;
import com.azure.core.util.polling.SyncPoller;
import com.azure.json.JsonProviders;
import com.azure.json.JsonReader;
import edu.rice.mea.icr.auth.UserAuthRepository;
import edu.rice.mea.icr.db.Bitstream;
import edu.rice.mea.icr.db.DBManager;
import edu.rice.mea.icr.db.Project;
import edu.rice.mea.icr.db.Rawdata;
import edu.rice.mea.icr.pdfDoc.ExtractFormulaCropsFromLayoutJson;
import edu.rice.mea.icr.pdfDoc.GenerateSearchablePDF;
import edu.rice.mea.icr.pdfDoc.ITextTaggedPDF;
import edu.rice.mea.icr.pdfDoc.LayoutPageTextExporter;
import edu.rice.mea.icr.pdfDoc.PdfTextLayerStripper;
import edu.rice.mea.icr.pdfDoc.VeraPDFReporter;
import edu.rice.mea.icr.vision.DocIntelligence;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageTree;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.springframework.web.multipart.MultipartFile;

@Service
public class DocService {
    private static final Logger logger = LoggerFactory.getLogger(DocService.class);
    private static final String ACCESSIBILITY_REPORT_SUFFIX = "accessibility-report";
    private static final String ACCESSIBILITY_REPORTS_DIR = "accessibilityReports";
    public static final String DIGITAL_BORN_REPORT_FILENAME = "digital_born_report.csv";
    public static final String DIGITAL_BORN_REPORTS_SUBDIR = "digitalBornReports";
    public static final String PAGE_TEXT_DIR = "pageText";
    private final String key;
    private final String endpoint;
    private final String baseDir;
    private final String username;
    private final String password;
    private final String url;
    private final UsageLogService usageLogService;
    private final UserAuthRepository userAuthRepository;
    private final DocLayoutService docLayoutService;
    private final LayoutJsonMathpixMergeService layoutJsonMathpixMergeService;
    private final LayoutJsonAltTextService layoutJsonAltTextService;

    @Autowired
    public DocService(DocIntelligenceProperties docIntelligenceProperties, UsageLogService usageLogService, UserAuthRepository userAuthRepository, DocLayoutService docLayoutService, LayoutJsonMathpixMergeService layoutJsonMathpixMergeService, LayoutJsonAltTextService layoutJsonAltTextService) {
        this.key = docIntelligenceProperties.getKey();
        this.endpoint = docIntelligenceProperties.getEndpoint();
        this.baseDir = docIntelligenceProperties.getBaseDIR();
        this.url = docIntelligenceProperties.getUrl();
        this.password = docIntelligenceProperties.getPassword();
        this.username = docIntelligenceProperties.getUsername();
        this.usageLogService = usageLogService;
        this.userAuthRepository = userAuthRepository;
        this.docLayoutService = docLayoutService;
        this.layoutJsonMathpixMergeService = layoutJsonMathpixMergeService;
        this.layoutJsonAltTextService = layoutJsonAltTextService;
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
     * Get the project path: userDir/projects/projectName
     */
    private String getProjectPath(Integer userId, String projectName) {
        return getUserDir(userId) + "projects" + File.separator + projectName.replace("..", "").trim();
    }

    /**
     * Runs OCR on a single uploaded file and returns the extracted text.
     * Also extracts formulas if present in the document.
     * Used by the /upload endpoint for single-file processing.
     */
    public String getOCRFromUpload(MultipartFile file, Integer userId) throws IOException {
        DocumentIntelligenceClient client = new DocumentIntelligenceClientBuilder()
                .credential(new AzureKeyCredential(this.key))
                .endpoint(this.endpoint)
                .httpClient(AzureClients.longTimeoutHttpClient())
                .buildClient();

        String modelId = "prebuilt-read";
        BinaryData documentData = BinaryData.fromBytes(file.getBytes());
        AnalyzeDocumentOptions options = new AnalyzeDocumentOptions(documentData);
        // Enable formula extraction
        options.setDocumentAnalysisFeatures(java.util.Arrays.asList(
                DocumentAnalysisFeature.FORMULAS
        ));

        String filename = file.getOriginalFilename();
        long filesize = file.getSize();
        try {
            SyncPoller<AnalyzeOperationDetails, AnalyzeResult> poller =
                    client.beginAnalyzeDocument(modelId, options);
            AnalyzeResult result = poller.getFinalResult();

            StringBuilder text = new StringBuilder();
            result.getPages().forEach(page ->
                    page.getWords().forEach(word -> text.append(word.getContent()).append(" "))
            );
            
            // Note: Formulas are enabled for searchable PDF generation, but prebuilt-read
            // doesn't expose formulas in the AnalyzeResult. Formulas will be included
            // in searchable PDFs when using getAzureSearchablePDF methods.
            
            // Log successful processing
            usageLogService.logUsage(userId, filename != null ? filename : "unknown", "completed", filesize, null, "upload");
            
            return text.toString().trim();
        } catch (Exception e) {
            // Log failed processing
            usageLogService.logUsage(userId, filename != null ? filename : "unknown", "failed", filesize, null, "upload");
            throw e;
        }
    }

    public String getOCR(String projectName, Integer userId) throws IOException {
        DocumentIntelligenceClient client = new DocumentIntelligenceClientBuilder()
                .credential(new AzureKeyCredential(this.key))
                .endpoint(this.endpoint)
                .httpClient(AzureClients.longTimeoutHttpClient())
                .buildClient();

        // Use username/projectname/ structure
        String projectPath = getProjectPath(userId, projectName);
        List<File> files = loadProjectFiles(projectPath);
        String modelId = "prebuilt-read";

        // make sure there is a json folder under the project folder;
        Map<String, Integer> jsonMap = new HashMap<>();
        String jsonDir = projectPath + File.separator + "json" + File.separator;
        File jd = new File(jsonDir);
        if (!jd.isDirectory()) {
            jd.mkdirs();
        }else{
            // load all json, no need to process those already processed
            List<File> jsonFiles = LoadJsonFiles(jsonDir);

            for (int i = 0; i < jsonFiles.size(); i++) {
                jsonMap.put(jsonFiles.get(i).getName(), i);
            }
        }

        // for url access
        //String documentUrl = "https://raw.githubusercontent.com/Azure-Samples/cognitive-services-REST-api-samples/master/curl/form-recognizer/rest-api/read.png";
        // for local access
        StringBuffer returnMessage = new StringBuffer();
        for (File file : files) {
            // check if json already exists
            String jsonFN = file.getName()+".json";
            if((!jsonMap.equals(null)) &&  jsonMap.containsKey(jsonFN)){
                returnMessage.append("Skip " + jsonFN + ". Already exists.");
                continue;
            }
            // save the result as json file first
            String fileName = file.getName();
            Path filePath = file.toPath();
            BinaryData ocrDocumentData = BinaryData.fromFile(filePath, (int) file.length());
            
            AnalyzeDocumentOptions options = new AnalyzeDocumentOptions(ocrDocumentData);
            // Enable formula extraction
            options.setDocumentAnalysisFeatures(java.util.Arrays.asList(
                    DocumentAnalysisFeature.FORMULAS
            ));

            long filesize = file.length();
            try {
                SyncPoller<AnalyzeOperationDetails, AnalyzeResult> analyzeOcrResultPoller =
                        client.beginAnalyzeDocument(modelId, options);

                AnalyzeResult analyzeOcrResult = analyzeOcrResultPoller.getFinalResult();

                String jsonfile = jsonDir + fileName +".json";
                System.out.println("Json file path: " + jsonfile);
                FileOutputStream outputStream = new FileOutputStream(jsonfile);
                analyzeOcrResult.toJson(outputStream);
                returnMessage.append("Processed " + fileName);
                
                // Log successful processing
                usageLogService.logUsage(userId, fileName, "completed", filesize, projectName, "getOCR");
            } catch (Exception e) {
                // Log failed processing
                usageLogService.logUsage(userId, fileName, "failed", file.length(), projectName, "getOCR");
                returnMessage.append("Failed " + fileName + ": " + e.getMessage());
            }
        };
        return returnMessage.toString();
    }

    /**
     * Generates searchable PDFs for all supported files in the project folder using Azure Document Intelligence.
     * Output is written to projectPath/AzureSearchablePDF/ with an "Azured-" prefix per file.
     * <p>
     * <b>Duplicate / repeating text:</b> Azure Document Intelligence <b>adds</b> an invisible OCR text layer
     * to the document; it does <b>not</b> remove or replace an existing text layer. If the input is a PDF
     * that already has a text layer (e.g. digital PDF or a previously OCRed file), the output will contain
     * both the original layer and the new layer, causing repeated text when searching or selecting.
     * To avoid this, use image-based inputs (scans, PNG, TIFF, JPEG) or pre-strip the text layer from
     * PDFs before processing (e.g. render to images or use a PDF tool to remove the existing text layer).
     */
    public String getSearchablePDF(String projectName, Integer userId) throws IOException {
        if (baseDir == null || baseDir.isEmpty()) {
            throw new IllegalStateException("doci.baseDIR is not configured in application.properties");
        }
        // Use username/projects/projectname/ structure
        String projectPath = getProjectPath(userId, projectName);
        File projectDir = new File(projectPath);
        if (!projectDir.exists() || !projectDir.isDirectory()) {
            throw new IllegalArgumentException("Project folder does not exist: " + projectPath);
        }

        DocumentIntelligenceAsyncClient asyncClient = new DocumentIntelligenceClientBuilder()
                .credential(new AzureKeyCredential(key))
                .endpoint(endpoint)
                .httpClient(AzureClients.longTimeoutHttpClient())
                .buildAsyncClient();

        System.out.println("projectPath: " + projectPath);

        StringBuffer returnMessage = new StringBuffer();
        // make sure there is a json folder under the project folder;
        Map<String, Integer> searchablePDFMap = new HashMap<>();
        // make sure there is an AzureSearchablePDF folder under the project folder;
        String spdfDir = projectPath + File.separator + "AzureSearchablePDF" + File.separator;
        File spdf = new File(spdfDir);
        if (!spdf.isDirectory()) {
            spdf.mkdirs();
        }else{
            // load all Azure searchable PDF, no need to process those already processed
            List<File> spdfFiles = loadProjectFiles(spdfDir);
            if(spdfFiles!=null) {
                for (int i = 0; i < spdfFiles.size(); i++) {
                    String spdfName = spdfFiles.get(i).getName();
                    // Store both with and without prefix for lookup
                    searchablePDFMap.put(spdfName, i);
                    // If file has Azured- prefix, also map original name
                    if (spdfName.startsWith("Azured-")) {
                        String originalName = spdfName.substring(7); // Remove "Azured-" prefix
                        searchablePDFMap.put(originalName, i);
                    }
                }
            }
        }
        List<File> files = DocIntelligence.LoadProjectFiles(projectPath);
        String modelId = "prebuilt-read";

        List<CompletableFuture<String>> tasks = new ArrayList<>();
        for (File file : files) {

            // check if searchable PDF already exists (with Azured- prefix)
            String fileName = file.getName();
            String spdfFN = "Azured-" + fileName;
            if((!searchablePDFMap.equals(null)) &&  searchablePDFMap.containsKey(spdfFN)){
                returnMessage.append("Skip " + fileName + ". Already exists as " + spdfFN + ".");
                continue;
            }

            // save the result as searchable PDF file first
            // Add "Azured-" prefix to the output filename
            String outputFileName = "Azured-" + fileName;
            long filesize = file.length();
            Path filePath = file.toPath();
            // For PDFs: strip existing text layer so Azure adds only one layer (avoids duplicate text)
            BinaryData ocrDocumentData;
            if (fileName.toLowerCase().endsWith(".pdf")) {
                byte[] raw = Files.readAllBytes(filePath);
                byte[] stripped = PdfTextLayerStripper.stripTextLayer(raw);
                ocrDocumentData = stripped != null ? BinaryData.fromBytes(stripped) : BinaryData.fromFile(filePath, (int) file.length());
            } else {
                ocrDocumentData = BinaryData.fromFile(filePath, (int) file.length());
            }
            // prepare AnalyzeDocumentOptions, to set output format as PDF and enable formulas
            AnalyzeDocumentOptions analyzeDocumentOptions = new AnalyzeDocumentOptions(ocrDocumentData);
            // Enable formula extraction - formulas will be included in the searchable PDF
            analyzeDocumentOptions.setDocumentAnalysisFeatures(java.util.Arrays.asList(
                    DocumentAnalysisFeature.FORMULAS
            ));
            List<AnalyzeOutputFormat> analyzeOutputFormats = new ArrayList<AnalyzeOutputFormat>();
            analyzeOutputFormats.add(AnalyzeOutputFormat.PDF);
            analyzeDocumentOptions.setOutput(analyzeOutputFormats);

            final String finalOutputFileName = outputFileName;
            final String finalFileName = fileName;
            final long finalFilesize = filesize;
            CompletableFuture<String> task = asyncClient
                    .beginAnalyzeDocument(modelId, analyzeDocumentOptions)
                    .last()
                    .flatMap(pollResponse -> {
                        AnalyzeOperationDetails details = pollResponse.getValue();
                        String resultId = details.getResultId();
                        return asyncClient.getAnalyzeResultPdf(modelId, resultId);
                    })
                    .flatMap(searchablePDF -> Mono.fromCallable(() -> {
                        String spdfFile = spdfDir + finalOutputFileName;
                        try (FileOutputStream spdfOS = new FileOutputStream(spdfFile)) {
                            spdfOS.write(searchablePDF.toBytes());
                        }
                        // Log successful processing
                        usageLogService.logUsage(userId, finalFileName, "completed", finalFilesize, projectName, "getAzureSearchablePDF");
                        return "Processed " + finalFileName + " → " + finalOutputFileName;
                    }))
                    .onErrorResume(error -> {
                        // Log failed processing
                        usageLogService.logUsage(userId, finalFileName, "failed", finalFilesize, projectName, "getAzureSearchablePDF");
                        return Mono.just("Failed " + finalFileName + ": " + error.getMessage());
                    })
                    .toFuture();
            tasks.add(task);
        }
        if (!tasks.isEmpty()) {
            CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).join();
            for (CompletableFuture<String> task : tasks) {
                returnMessage.append(task.join());
            }
        }
        return returnMessage.toString();
    }

    /**
     * Generates searchable PDFs from Azure layout JSON using PDFBox.
     * Requires layout JSON to exist (run getLayoutJson first). Uses PdfTextLayerStripper
     * to remove existing OCR layer from PDF inputs before overlaying text from the JSON.
     */
    public String getSearchablePDFFromLayoutJson(String projectName, Integer userId) throws IOException {
        return getSearchablePDFFromLayoutJson(projectName, userId, false, false);
    }

    public String getSearchablePDFFromLayoutJson(String projectName, Integer userId, boolean forceRefresh) throws IOException {
        return getSearchablePDFFromLayoutJson(projectName, userId, forceRefresh, false);
    }

    public String getSearchablePDFFromLayoutJson(String projectName, Integer userId, boolean forceRefresh, boolean enableFormulas) throws IOException {
        if (baseDir == null || baseDir.isEmpty()) {
            throw new IllegalStateException("doci.baseDIR is not configured in application.properties");
        }
        String projectPath = getProjectPath(userId, projectName);
        File projectDir = new File(projectPath);
        if (!projectDir.exists() || !projectDir.isDirectory()) {
            throw new IllegalArgumentException("Project folder does not exist: " + projectPath);
        }

        // Resolve to absolute path so layoutJson and searchablePDF are always under the same project dir
        Path projectPathAbsolute = Paths.get(projectPath).toAbsolutePath().normalize();
        String layoutJsonDirPath = projectPathAbsolute + File.separator + "layoutJson" + File.separator;
        String spdfDir = projectPathAbsolute + File.separator + "searchablePDF" + File.separator;
        new File(spdfDir).mkdirs();
        logger.info("getSearchablePDFFromLayoutJson: projectPath={}, layoutJsonDir={}", projectPathAbsolute, layoutJsonDirPath);

        Map<String, Integer> searchablePDFMap = new HashMap<>();
        List<File> spdfFiles = loadProjectFiles(spdfDir);
        if (spdfFiles != null) {
            for (File f : spdfFiles) {
                String name = f.getName();
                searchablePDFMap.put(name, 0);
                if (name.startsWith("OCRed-")) searchablePDFMap.put(name.substring(6), 0);
            }
        }

        List<File> sourceFiles = DocIntelligence.LoadProjectFiles(projectPathAbsolute.toString());
        if (sourceFiles == null) sourceFiles = new ArrayList<>();
        logger.info("getSearchablePDFFromLayoutJson: found {} source file(s) in project", sourceFiles.size());
        StringBuffer returnMessage = new StringBuffer();
        for (File sourceFile : sourceFiles) {
            String fileName = sourceFile.getName();
            int lastDot = fileName.lastIndexOf('.');
            String baseName = (lastDot > 0) ? fileName.substring(0, lastDot) : fileName;
            String outputName = "OCRed-" + baseName + ".pdf";
            if (!forceRefresh && (searchablePDFMap.containsKey(outputName) || searchablePDFMap.containsKey("OCRed-" + baseName))) {
                returnMessage.append("Skip ").append(fileName).append(": already exists. ");
                continue;
            }
            File outputFile = new File(spdfDir + outputName);
            try {
                logger.info("getSearchablePDFFromLayoutJson: getting layout JSON for {} (layoutDir={})", fileName, layoutJsonDirPath);
                File layoutJsonFile = resolvePreferredLayoutJsonForSearchablePdf(
                        sourceFile, layoutJsonDirPath, projectName, userId, forceRefresh, enableFormulas);
                if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
                    logger.warn("getSearchablePDFFromLayoutJson: getOrCreateLayoutJsonForFile returned null for {}", fileName);
                    usageLogService.logUsage(userId, sourceFile.getName(), "failed", sourceFile.length(), projectName, "getSearchablePDF");
                    returnMessage.append("Failed ").append(fileName).append(": could not get layout JSON. ");
                    continue;
                }

                boolean ok = GenerateSearchablePDF.generate(sourceFile, layoutJsonFile, outputFile);
                if (ok) {
                    usageLogService.logUsage(userId, sourceFile.getName(), "completed", sourceFile.length(), projectName, "getSearchablePDF");
                    returnMessage.append("Processed ").append(fileName).append(" → ").append(outputName).append(". ");
                } else {
                    usageLogService.logUsage(userId, sourceFile.getName(), "failed", sourceFile.length(), projectName, "getSearchablePDF");
                    returnMessage.append("Failed ").append(fileName).append(". ");
                }
            } catch (Exception e) {
                usageLogService.logUsage(userId, sourceFile.getName(), "failed", sourceFile.length(), projectName, "getSearchablePDF");
                returnMessage.append("Failed ").append(fileName).append(": ").append(e.getMessage()).append(". ");
            }
        }
        return returnMessage.toString().trim();
    }

    private File findSourceFile(String projectPath, String baseName) {
        for (String ext : new String[]{".pdf", ".png", ".tif", ".tiff", ".jpg", ".jpeg", ".bmp"}) {
            File f = new File(projectPath + File.separator + baseName + ext);
            if (f.exists() && f.isFile()) return f;
        }
        return null;
    }

    private List<File> loadLayoutJsonFiles(String layoutJsonDir) {
        List<File> list = new ArrayList<>();
        File dir = new File(layoutJsonDir);
        if (!dir.isDirectory()) return list;
        File[] files = dir.listFiles((d, n) -> n != null && n.toLowerCase().endsWith(".json") && !n.contains(".."));
        if (files != null) {
            for (File f : files) list.add(f);
        }
        return list;
    }

    /**
     * Upload flow (no project): saves each file to username/, gets or creates layout JSON
     * in username/layoutJson/, then generates searchable PDF via layout + PDFBox and saves
     * to username/searchablePDF/.
     *
     * @param files  Array of uploaded files
     * @param userId User ID for logging
     * @return Map containing list of processed files with download info
     */
    public Map<String, Object> getSearchablePDFFromUpload(MultipartFile[] files, Integer userId) throws IOException {
        return getSearchablePDFFromUpload(files, userId, false, false);
    }

    public Map<String, Object> getSearchablePDFFromUpload(MultipartFile[] files, Integer userId, boolean forceRefresh) throws IOException {
        return getSearchablePDFFromUpload(files, userId, forceRefresh, false);
    }

    public Map<String, Object> getSearchablePDFFromUpload(MultipartFile[] files, Integer userId, boolean forceRefresh, boolean enableFormulas) throws IOException {
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("No files provided");
        }

        String userDirPath = Paths.get(getUserDir(userId)).toAbsolutePath().normalize().toString();
        if (!userDirPath.endsWith(File.separator)) {
            userDirPath = userDirPath + File.separator;
        }
        String layoutJsonDirPath = userDirPath + "layoutJson" + File.separator;
        String searchablePdfDirPath = userDirPath + "searchablePDF" + File.separator;

        new File(layoutJsonDirPath).mkdirs();
        new File(searchablePdfDirPath).mkdirs();

        logger.info("getSearchablePDFFromUpload: userDir={}, layoutJsonDir={}", userDirPath, layoutJsonDirPath);

        List<Map<String, String>> results = new ArrayList<>();
        for (MultipartFile file : files) {
            if (file.isEmpty()) continue;
            String originalFileName = file.getOriginalFilename();
            if (originalFileName == null || originalFileName.isEmpty()) continue;

            long filesize = file.getSize();
            Map<String, String> result = new LinkedHashMap<>();
            result.put("originalName", originalFileName);

            int lastDot = originalFileName.lastIndexOf('.');
            String baseName = (lastDot > 0) ? originalFileName.substring(0, lastDot) : originalFileName;
            String outputFileName = "OCRed-" + baseName + ".pdf";

            try {
                // Save uploaded file to user dir
                File sourceFile = new File(userDirPath + originalFileName);
                try (FileOutputStream fos = new FileOutputStream(sourceFile)) {
                    fos.write(file.getBytes());
                }

                File layoutJsonFile = resolvePreferredLayoutJsonForSearchablePdf(
                        sourceFile, layoutJsonDirPath, null, userId, forceRefresh, enableFormulas);
                if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
                    logger.warn("getSearchablePDFFromUpload: could not get layout JSON for {}", originalFileName);
                    usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "getSearchablePDF");
                    result.put("error", "Could not get layout JSON");
                    results.add(result);
                    continue;
                }

                File outputFile = new File(searchablePdfDirPath + outputFileName);
                boolean ok = GenerateSearchablePDF.generate(sourceFile, layoutJsonFile, outputFile);
                if (ok) {
                    usageLogService.logUsage(userId, originalFileName, "completed", filesize, null, "getSearchablePDF");
                    result.put("fileName", outputFileName);
                    result.put("filePath", outputFile.getAbsolutePath());
                } else {
                    usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "getSearchablePDF");
                    result.put("error", "GenerateSearchablePDF failed");
                }
            } catch (Exception e) {
                logger.warn("getSearchablePDFFromUpload: failed for {}: {}", originalFileName, e.getMessage());
                usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "getSearchablePDF");
                result.put("error", "Failed: " + e.getMessage());
            }
            results.add(result);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("files", results);
        return response;
    }

    /**
     * Full pipeline for resolving the best layout JSON to use for searchable PDF generation:
     * <ol>
     *   <li>If {@code <source>.mathpix-layout.json} already exists, return it immediately.</li>
     *   <li>Otherwise call Azure Layout to create {@code <source>.json} if it does not exist yet.</li>
     *   <li>Copy the base JSON to {@code <source>.mathpix-layout.json} and run the Mathpix formula
     *       merge (no-op when there are no formulas or Mathpix is not configured).</li>
     *   <li>Return the Mathpix-enhanced file, or fall back to the base Azure JSON if enhancement fails.</li>
     * </ol>
     */
    private File resolvePreferredLayoutJsonForSearchablePdf(File sourceFile, String layoutJsonDirPath, String projectName, Integer userId) throws IOException {
        return resolvePreferredLayoutJsonForSearchablePdf(sourceFile, layoutJsonDirPath, projectName, userId, false, false);
    }

    private File resolvePreferredLayoutJsonForSearchablePdf(File sourceFile, String layoutJsonDirPath, String projectName, Integer userId, boolean forceRefresh) throws IOException {
        return resolvePreferredLayoutJsonForSearchablePdf(sourceFile, layoutJsonDirPath, projectName, userId, forceRefresh, false);
    }

    private File resolvePreferredLayoutJsonForSearchablePdf(File sourceFile, String layoutJsonDirPath, String projectName, Integer userId, boolean forceRefresh, boolean enableFormulas) throws IOException {
        if (sourceFile == null || !sourceFile.isFile()) return null;
        if (layoutJsonDirPath == null) return null;
        File layoutDir = new File(layoutJsonDirPath);
        if (!layoutDir.isDirectory()) {
            layoutDir.mkdirs();
        }

        File merged = new File(layoutDir, sourceFile.getName() + ".mathpix-layout.json");
        File azureBase = new File(layoutDir, sourceFile.getName() + ".json");

        // Force refresh must not silently drop Formula tags: if the previous cache
        // was formulas-enabled (or already contains formula regions) but the UI
        // checkbox was left off, keep the formulas feature for regeneration.
        boolean effectiveFormulas = enableFormulas;
        if (forceRefresh) {
            boolean hadFormulas =
                    DocLayoutService.wasProducedWithFormulasFeature(merged)
                    || DocLayoutService.wasProducedWithFormulasFeature(azureBase)
                    || DocLayoutService.layoutJsonHasAnyFormulaRegions(merged)
                    || DocLayoutService.layoutJsonHasAnyFormulaRegions(azureBase);
            if (hadFormulas && !enableFormulas) {
                logger.warn("resolveLayoutJson: forceRefresh on {} — previous layout had formulas but enableFormulas=false; regenerating WITH Azure FORMULAS so Formula tags are not lost",
                        sourceFile.getName());
                effectiveFormulas = true;
            }
            if (merged.isFile()) {
                DocLayoutService.deleteLayoutJsonAndMarker(merged);
                logger.info("resolveLayoutJson: forceRefresh — deleted cached Mathpix-merged JSON: {}", merged.getName());
            }
            if (azureBase.isFile()) {
                DocLayoutService.deleteLayoutJsonAndMarker(azureBase);
                logger.info("resolveLayoutJson: forceRefresh — deleted cached Azure layout JSON: {}", azureBase.getName());
            }
        }
        // Mathpix-merged cache only applies when formulas were requested AND the
        // cache was produced with the formulas feature (or already has formula regions).
        if (effectiveFormulas && !forceRefresh && merged.isFile() && merged.length() > 0
                && DocLayoutService.wasProducedWithFormulasFeature(merged)) {
            logger.info("resolveLayoutJson: reusing existing Mathpix-merged JSON: {}", merged.getAbsolutePath());
            return merged;
        }

        // Step 2 – ensure base Azure layout JSON exists (calls Azure if needed).
        File base = docLayoutService.getOrCreateLayoutJsonForFile(
                sourceFile, layoutJsonDirPath, projectName, userId, effectiveFormulas);
        if (base == null || !base.isFile() || base.length() == 0) {
            logger.warn("resolveLayoutJson: could not obtain base layout JSON for {}", sourceFile.getName());
            return null;
        }
        if (effectiveFormulas && !DocLayoutService.layoutJsonHasAnyFormulaRegions(base)) {
            logger.warn("resolveLayoutJson: enableFormulas/effectiveFormulas=true but Azure layout for {} has 0 formula regions — Formula tags will be missing (check Azure FORMULAS feature / document content)",
                    sourceFile.getName());
        }

        // Step 3 – Mathpix formula merge only when formulas are enabled.
        if (effectiveFormulas && sourceFile.getName().toLowerCase().endsWith(".pdf")) {
            try {
                Files.copy(base.toPath(), merged.toPath(), StandardCopyOption.REPLACE_EXISTING);
                layoutJsonMathpixMergeService.enhanceLayoutJsonWithMathpixViaFormulaCropsIfPossible(
                        sourceFile, merged, layoutDir);
                if (merged.isFile() && merged.length() > 0) {
                    DocLayoutService.markFormulasFeatureEnabled(merged);
                    logger.info("resolveLayoutJson: using Mathpix-text-enhanced layout JSON: {}", merged.getAbsolutePath());
                    return merged;
                }
            } catch (Exception e) {
                logger.warn("resolveLayoutJson: Mathpix text enhancement failed for {}; falling back to base JSON: {}",
                        sourceFile.getName(), e.getMessage());
                // Clean up the partial merged file so next call retries.
                if (merged.exists()) merged.delete();
            }
        }

        // Step 4 – fall back to base Azure layout JSON.
        logger.info("resolveLayoutJson: using base Azure layout JSON: {}", base.getAbsolutePath());
        return base;
    }

    /**
     * Removes any leading {@code OCRed-} prefix from a base filename (sans extension),
     * so outputs derived from a user-supplied searchable PDF aren't double-prefixed.
     * Example: {@code "OCRed-foo"} → {@code "foo"}; {@code "bar"} → {@code "bar"}.
     */
    private static String stripOcredPrefix(String baseName) {
        return (baseName != null && baseName.startsWith("OCRed-"))
                ? baseName.substring("OCRed-".length())
                : baseName;
    }

    /**
     * Locates a usable layout JSON for tagging the given source PDF, accepting
     * filename variants so an uploaded {@code OCRed-foo.pdf} can reuse a layout JSON
     * generated earlier for {@code foo.pdf} (and vice-versa).  Priority:
     * <ol>
     *   <li>{@code <name>.mathpix-layout.json}</li>
     *   <li>{@code <name>.json}</li>
     *   <li>If {@code name} starts with {@code OCRed-} — same two suffixes on the
     *       prefix-stripped name.</li>
     *   <li>If {@code name} doesn't start with {@code OCRed-} — same two suffixes
     *       on the {@code OCRed-}-prefixed name.</li>
     *   <li>If none found (or {@code forceRefresh}): call Azure (chunked when needed)
     *       and run the Mathpix merge as
     *       {@link #resolvePreferredLayoutJsonForSearchablePdf}.</li>
     * </ol>
     * When {@code forceRefresh} is true, every matching candidate file is deleted
     * first, so the regenerated layout JSON is always derived from a fresh Azure call.
     */
    private File resolveLayoutJsonForTagging(File sourceFile, String layoutJsonDirPath,
                                             String projectName, Integer userId,
                                             boolean forceRefresh) throws IOException {
        return resolveLayoutJsonForTagging(sourceFile, layoutJsonDirPath, projectName, userId, forceRefresh, false);
    }

    private File resolveLayoutJsonForTagging(File sourceFile, String layoutJsonDirPath,
                                             String projectName, Integer userId,
                                             boolean forceRefresh, boolean enableFormulas) throws IOException {
        if (sourceFile == null || !sourceFile.isFile()) return null;
        if (layoutJsonDirPath == null) return null;
        File layoutDir = new File(layoutJsonDirPath);
        if (!layoutDir.isDirectory() && !layoutDir.mkdirs()) {
            return null;
        }

        String name = sourceFile.getName();
        List<File> candidates = new ArrayList<>();
        // Prefer Mathpix-merged only when formulas are enabled for this run.
        // (effectiveFormulas may also be inferred later inside resolvePreferred…)
        if (enableFormulas) {
            candidates.add(new File(layoutDir, name + ".mathpix-layout.json"));
        }
        candidates.add(new File(layoutDir, name + ".json"));
        if (name.startsWith("OCRed-")) {
            String stripped = name.substring("OCRed-".length());
            if (enableFormulas) {
                candidates.add(new File(layoutDir, stripped + ".mathpix-layout.json"));
            }
            candidates.add(new File(layoutDir, stripped + ".json"));
        } else {
            String prefixed = "OCRed-" + name;
            if (enableFormulas) {
                candidates.add(new File(layoutDir, prefixed + ".mathpix-layout.json"));
            }
            candidates.add(new File(layoutDir, prefixed + ".json"));
        }

        // Before deleting on forceRefresh, detect prior formula layout so
        // resolvePreferred… can keep Azure FORMULAS even if the checkbox was off.
        boolean priorHadFormulas = false;
        for (File c : candidates) {
            if (DocLayoutService.wasProducedWithFormulasFeature(c)
                    || DocLayoutService.layoutJsonHasAnyFormulaRegions(c)) {
                priorHadFormulas = true;
                break;
            }
        }
        boolean effectiveFormulas = enableFormulas || (forceRefresh && priorHadFormulas);
        if (forceRefresh && priorHadFormulas && !enableFormulas) {
            logger.warn("resolveLayoutJsonForTagging: forceRefresh on {} — prior layout had formulas; regenerating WITH formulas (checkbox was off)",
                    name);
        }

        if (forceRefresh) {
            for (File c : candidates) {
                if (c.isFile()) {
                    DocLayoutService.deleteLayoutJsonAndMarker(c);
                    logger.info("resolveLayoutJsonForTagging: forceRefresh — deleted {}", c.getName());
                }
            }
        } else {
            for (File c : candidates) {
                if (c.isFile() && c.length() > 0) {
                    if (effectiveFormulas && !DocLayoutService.wasProducedWithFormulasFeature(c)) {
                        logger.info("resolveLayoutJsonForTagging: skipping {} — formulas required but layout was not produced with Azure FORMULAS",
                                c.getName());
                        continue;
                    }
                    logger.info("resolveLayoutJsonForTagging: reusing existing layout JSON {}",
                            c.getAbsolutePath());
                    return c;
                }
            }
        }

        // No usable cached layout JSON — generate one (Azure + optional Mathpix).
        return resolvePreferredLayoutJsonForSearchablePdf(
                sourceFile, layoutJsonDirPath, projectName, userId, forceRefresh, effectiveFormulas);
    }

    /**
     * Builds a tagged PDF (PDF/UA via iText) for each supported file in a project folder.
     * Uses {@link #resolveLayoutJsonForTagging} for layout JSON, then writes
     * {@code Tagged-&lt;base&gt;.pdf} directly via {@link ITextTaggedPDF} — no OCR
     * intermediate.  The source PDF may be digital-born, already-OCR'd, or scanned;
     * {@link ITextTaggedPDF} renders pages itself and overlays invisible tagged text
     * from the layout JSON, so a separate searchable-PDF step is redundant.
     */
    public String taggingPdfFromProject(String projectName, Integer userId, boolean forceRefresh) throws IOException {
        return taggingPdfFromProject(projectName, userId, forceRefresh, false, false, null, null);
    }

    public String taggingPdfFromProject(String projectName, Integer userId, boolean forceRefresh, boolean enableFormulas) throws IOException {
        return taggingPdfFromProject(projectName, userId, forceRefresh, enableFormulas, false, null, null);
    }

    public String taggingPdfFromProject(String projectName, Integer userId, boolean forceRefresh, boolean enableFormulas,
                                        boolean enableAltText, String altTextProvider, String altTextModel) throws IOException {
        if (baseDir == null || baseDir.isEmpty()) {
            throw new IllegalStateException("doci.baseDIR is not configured in application.properties");
        }
        String projectPath = getProjectPath(userId, projectName);
        File projectDir = new File(projectPath);
        if (!projectDir.exists() || !projectDir.isDirectory()) {
            throw new IllegalArgumentException("Project folder does not exist: " + projectPath);
        }
        Path projectPathAbsolute = Paths.get(projectPath).toAbsolutePath().normalize();
        String layoutJsonDirPath = projectPathAbsolute + File.separator + "layoutJson" + File.separator;
        String spdfDir = projectPathAbsolute + File.separator + "searchablePDF" + File.separator;
        new File(spdfDir).mkdirs();

        List<File> sourceFiles = DocIntelligence.LoadProjectFiles(projectPathAbsolute.toString());
        if (sourceFiles == null) sourceFiles = new ArrayList<>();
        logger.info("taggingPdfFromProject: projectPath={}, found {} source file(s), enableAltText={}",
                projectPathAbsolute, sourceFiles.size(), enableAltText);
        StringBuilder returnMessage = new StringBuilder();

        for (File sourceFile : sourceFiles) {
            String fileName = sourceFile.getName();
            int lastDot = fileName.lastIndexOf('.');
            String baseName = (lastDot > 0) ? fileName.substring(0, lastDot) : fileName;
            // Strip any leading "OCRed-" so a user-supplied searchable PDF doesn't
            // produce "Tagged-OCRed-foo.pdf".
            String taggedName = "Tagged-" + stripOcredPrefix(baseName) + ".pdf";
            try {
                File layoutJsonFile = resolveLayoutJsonForTagging(
                        sourceFile, layoutJsonDirPath, projectName, userId, forceRefresh, enableFormulas);
                if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
                    logger.warn("taggingPdfFromProject: no layout JSON for {}", fileName);
                    usageLogService.logUsage(userId, sourceFile.getName(), "failed", sourceFile.length(), projectName, "taggingPdf");
                    returnMessage.append("Failed ").append(fileName).append(": could not get layout JSON. ");
                    continue;
                }
                // Generate figure alt text via configured vision LLM (best-effort) before tagging.
                try {
                    layoutJsonAltTextService.enhanceLayoutJsonWithAltTextIfPossible(
                            sourceFile, layoutJsonFile, layoutJsonFile.getParentFile(),
                            forceRefresh, enableAltText, altTextProvider, altTextModel);
                } catch (Exception altEx) {
                    logger.warn("Alt-text enhancement failed for {}; continuing tagging without it: {}",
                            fileName, altEx.getMessage());
                }
                File taggedFile = new File(spdfDir, taggedName);
                boolean taggedOk = ITextTaggedPDF.generate(sourceFile, layoutJsonFile, taggedFile);
                if (taggedOk) {
                    usageLogService.logUsage(userId, sourceFile.getName(), "completed", sourceFile.length(), projectName, "taggingPdf");
                    returnMessage.append("Tagged ").append(fileName).append(" → ").append(taggedName).append(". ");
                } else {
                    usageLogService.logUsage(userId, sourceFile.getName(), "failed", sourceFile.length(), projectName, "taggingPdf");
                    returnMessage.append("Failed ").append(fileName).append(": iText tagging failed. ");
                }
            } catch (Exception e) {
                logger.warn("taggingPdfFromProject: failed for {}: {}", fileName, e.getMessage());
                usageLogService.logUsage(userId, sourceFile.getName(), "failed", sourceFile.length(), projectName, "taggingPdf");
                returnMessage.append("Failed ").append(fileName).append(": ").append(e.getMessage()).append(". ");
            }
        }
        return returnMessage.toString().trim();
    }

    /**
     * Upload flow: saves files under the user directory, resolves layout JSON
     * (reusing one for a sibling filename when sensible — see
     * {@link #resolveLayoutJsonForTagging}), then writes {@code Tagged-&lt;base&gt;.pdf}
     * directly via {@link ITextTaggedPDF}.  No OCR intermediate is generated, so
     * uploading an already-searchable {@code OCRed-foo.pdf} doesn't trigger a
     * redundant re-OCR pass and digital-born PDFs are tagged without OCR.
     */
    public Map<String, Object> taggingPdfFromUpload(MultipartFile[] files, Integer userId, boolean forceRefresh) throws IOException {
        return taggingPdfFromUpload(files, userId, forceRefresh, false, false, null, null);
    }

    public Map<String, Object> taggingPdfFromUpload(MultipartFile[] files, Integer userId, boolean forceRefresh, boolean enableFormulas) throws IOException {
        return taggingPdfFromUpload(files, userId, forceRefresh, enableFormulas, false, null, null);
    }

    public Map<String, Object> taggingPdfFromUpload(MultipartFile[] files, Integer userId, boolean forceRefresh, boolean enableFormulas,
                                                    boolean enableAltText, String altTextProvider, String altTextModel) throws IOException {
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("No files provided");
        }
        String userDirPath = Paths.get(getUserDir(userId)).toAbsolutePath().normalize().toString();
        if (!userDirPath.endsWith(File.separator)) {
            userDirPath = userDirPath + File.separator;
        }
        String layoutJsonDirPath = userDirPath + "layoutJson" + File.separator;
        String searchablePdfDirPath = userDirPath + "searchablePDF" + File.separator;
        new File(layoutJsonDirPath).mkdirs();
        new File(searchablePdfDirPath).mkdirs();

        logger.info("taggingPdfFromUpload: userDir={}, layoutJsonDir={}, forceRefresh={}, enableAltText={}",
                userDirPath, layoutJsonDirPath, forceRefresh, enableAltText);
        List<Map<String, String>> results = new ArrayList<>();
        for (MultipartFile file : files) {
            if (file.isEmpty()) continue;
            String originalFileName = file.getOriginalFilename();
            if (originalFileName == null || originalFileName.isEmpty()) continue;

            long filesize = file.getSize();
            Map<String, String> result = new LinkedHashMap<>();
            result.put("originalName", originalFileName);

            int lastDot = originalFileName.lastIndexOf('.');
            String baseName = (lastDot > 0) ? originalFileName.substring(0, lastDot) : originalFileName;
            String taggedName = "Tagged-" + stripOcredPrefix(baseName) + ".pdf";

            try {
                File sourceFile = new File(userDirPath + originalFileName);
                try (FileOutputStream fos = new FileOutputStream(sourceFile)) {
                    fos.write(file.getBytes());
                }
                File layoutJsonFile = resolveLayoutJsonForTagging(
                        sourceFile, layoutJsonDirPath, null, userId, forceRefresh, enableFormulas);
                if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
                    logger.warn("taggingPdfFromUpload: could not get layout JSON for {}", originalFileName);
                    usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "taggingPdf");
                    result.put("error", "Could not get layout JSON");
                    results.add(result);
                    continue;
                }
                // Generate figure alt text via configured vision LLM (best-effort) before tagging.
                try {
                    layoutJsonAltTextService.enhanceLayoutJsonWithAltTextIfPossible(
                            sourceFile, layoutJsonFile, layoutJsonFile.getParentFile(),
                            forceRefresh, enableAltText, altTextProvider, altTextModel);
                } catch (Exception altEx) {
                    logger.warn("Alt-text enhancement failed for {}; continuing tagging without it: {}",
                            originalFileName, altEx.getMessage());
                }
                File taggedFile = new File(searchablePdfDirPath, taggedName);
                boolean taggedOk = ITextTaggedPDF.generate(sourceFile, layoutJsonFile, taggedFile);
                if (taggedOk) {
                    usageLogService.logUsage(userId, originalFileName, "completed", filesize, null, "taggingPdf");
                    result.put("fileName", taggedName);
                    result.put("filePath", taggedFile.getAbsolutePath());
                    result.put("layoutJsonFileName", layoutJsonFile.getName());
                } else {
                    usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "taggingPdf");
                    result.put("error", "ITextTaggedPDF generation failed");
                }
            } catch (Exception e) {
                logger.warn("taggingPdfFromUpload: failed for {}: {}", originalFileName, e.getMessage());
                usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "taggingPdf");
                result.put("error", "Failed: " + e.getMessage());
            }
            results.add(result);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("files", results);
        return response;
    }

    private static LayoutPageTextExporter.FigureTextMode parsePageTextFigureMode(String mode) {
        if (mode != null && "textOnly".equalsIgnoreCase(mode.trim())) {
            return LayoutPageTextExporter.FigureTextMode.TEXT_ONLY;
        }
        return LayoutPageTextExporter.FigureTextMode.WITH_ALT_TEXT;
    }

    private File writePageTextZip(File layoutJsonFile, String pageTextDirPath, String sourceBaseName,
                                  String pageTextFigureMode) throws IOException {
        File pageTextDir = new File(pageTextDirPath);
        pageTextDir.mkdirs();
        return LayoutPageTextExporter.exportZip(
                layoutJsonFile, pageTextDir, sourceBaseName, parsePageTextFigureMode(pageTextFigureMode));
    }

    /**
     * Project mode: resolves layout JSON per source file, writes per-page text files and a zip under
     * {@code pageText/}. Optionally writes {@code Tagged-&lt;base&gt;.pdf} using the same JSON.
     */
    public String exportPageTextFromProject(String projectName, Integer userId, boolean forceRefresh,
                                            boolean enableFormulas, boolean enableAltText,
                                            String altTextProvider, String altTextModel,
                                            String pageTextFigureMode, boolean enableAccessiblePdf) throws IOException {
        if (baseDir == null || baseDir.isEmpty()) {
            throw new IllegalStateException("doci.baseDIR is not configured in application.properties");
        }
        String projectPath = getProjectPath(userId, projectName);
        File projectDir = new File(projectPath);
        if (!projectDir.exists() || !projectDir.isDirectory()) {
            throw new IllegalArgumentException("Project folder does not exist: " + projectPath);
        }
        Path projectPathAbsolute = Paths.get(projectPath).toAbsolutePath().normalize();
        String layoutJsonDirPath = projectPathAbsolute + File.separator + "layoutJson" + File.separator;
        String pageTextDirPath = projectPathAbsolute + File.separator + PAGE_TEXT_DIR + File.separator;
        String searchablePdfDirPath = projectPathAbsolute + File.separator + "searchablePDF" + File.separator;
        new File(pageTextDirPath).mkdirs();

        List<File> sourceFiles = DocIntelligence.LoadProjectFiles(projectPathAbsolute.toString());
        if (sourceFiles == null) sourceFiles = new ArrayList<>();
        logger.info("exportPageTextFromProject: projectPath={}, {} source file(s), figureMode={}, enableAccessiblePdf={}",
                projectPathAbsolute, sourceFiles.size(), pageTextFigureMode, enableAccessiblePdf);
        StringBuilder returnMessage = new StringBuilder();

        for (File sourceFile : sourceFiles) {
            String fileName = sourceFile.getName();
            int lastDot = fileName.lastIndexOf('.');
            String baseName = (lastDot > 0) ? fileName.substring(0, lastDot) : fileName;
            try {
                File layoutJsonFile = resolveLayoutJsonForTagging(
                        sourceFile, layoutJsonDirPath, projectName, userId, forceRefresh, enableFormulas);
                if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
                    usageLogService.logUsage(userId, fileName, "failed", sourceFile.length(), projectName, "exportPageText");
                    returnMessage.append("Failed ").append(fileName).append(": could not get layout JSON. ");
                    continue;
                }
                try {
                    layoutJsonAltTextService.enhanceLayoutJsonWithAltTextIfPossible(
                            sourceFile, layoutJsonFile, layoutJsonFile.getParentFile(),
                            forceRefresh, enableAltText, altTextProvider, altTextModel);
                } catch (Exception altEx) {
                    logger.warn("Alt-text enhancement failed for {}; continuing page-text export: {}",
                            fileName, altEx.getMessage());
                }
                File zipFile = writePageTextZip(layoutJsonFile, pageTextDirPath, baseName, pageTextFigureMode);
                returnMessage.append("Exported page text for ").append(fileName)
                        .append(" → ").append(zipFile.getName()).append(". ");
                String taggedName = generateTaggedPdfIfEnabled(
                        sourceFile, layoutJsonFile, new File(searchablePdfDirPath), baseName, enableAccessiblePdf);
                if (taggedName != null) {
                    returnMessage.append("Tagged ").append(fileName).append(" → ").append(taggedName).append(". ");
                } else if (enableAccessiblePdf) {
                    returnMessage.append("Accessible PDF failed for ").append(fileName).append(". ");
                }
                usageLogService.logUsage(userId, fileName, "completed", sourceFile.length(), projectName, "exportPageText");
            } catch (Exception e) {
                logger.warn("exportPageTextFromProject: failed for {}: {}", fileName, e.getMessage());
                usageLogService.logUsage(userId, fileName, "failed", sourceFile.length(), projectName, "exportPageText");
                returnMessage.append("Failed ").append(fileName).append(": ").append(e.getMessage()).append(". ");
            }
        }
        return returnMessage.toString().trim();
    }

    /**
     * Upload mode: saves files, resolves layout JSON, writes per-page text + zip under {@code pageText/}.
     * Optionally writes {@code Tagged-&lt;base&gt;.pdf} using the same JSON.
     */
    public Map<String, Object> exportPageTextFromUpload(MultipartFile[] files, Integer userId, boolean forceRefresh,
                                                        boolean enableFormulas, boolean enableAltText,
                                                        String altTextProvider, String altTextModel,
                                                        String pageTextFigureMode, boolean enableAccessiblePdf) throws IOException {
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("No files provided");
        }
        String userDirPath = Paths.get(getUserDir(userId)).toAbsolutePath().normalize().toString();
        if (!userDirPath.endsWith(File.separator)) {
            userDirPath = userDirPath + File.separator;
        }
        String layoutJsonDirPath = userDirPath + "layoutJson" + File.separator;
        String pageTextDirPath = userDirPath + PAGE_TEXT_DIR + File.separator;
        String searchablePdfDirPath = userDirPath + "searchablePDF" + File.separator;
        new File(layoutJsonDirPath).mkdirs();
        new File(pageTextDirPath).mkdirs();

        List<Map<String, String>> results = new ArrayList<>();
        for (MultipartFile file : files) {
            if (file.isEmpty()) continue;
            String originalFileName = file.getOriginalFilename();
            if (originalFileName == null || originalFileName.isEmpty()) continue;

            long filesize = file.getSize();
            Map<String, String> result = new LinkedHashMap<>();
            result.put("originalName", originalFileName);
            int lastDot = originalFileName.lastIndexOf('.');
            String baseName = (lastDot > 0) ? originalFileName.substring(0, lastDot) : originalFileName;

            try {
                File sourceFile = new File(userDirPath + originalFileName);
                try (FileOutputStream fos = new FileOutputStream(sourceFile)) {
                    fos.write(file.getBytes());
                }
                File layoutJsonFile = resolveLayoutJsonForTagging(
                        sourceFile, layoutJsonDirPath, null, userId, forceRefresh, enableFormulas);
                if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
                    usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "exportPageText");
                    result.put("error", "Could not get layout JSON");
                    results.add(result);
                    continue;
                }
                try {
                    layoutJsonAltTextService.enhanceLayoutJsonWithAltTextIfPossible(
                            sourceFile, layoutJsonFile, layoutJsonFile.getParentFile(),
                            forceRefresh, enableAltText, altTextProvider, altTextModel);
                } catch (Exception altEx) {
                    logger.warn("Alt-text enhancement failed for {}; continuing page-text export: {}",
                            originalFileName, altEx.getMessage());
                }
                File zipFile = writePageTextZip(layoutJsonFile, pageTextDirPath, baseName, pageTextFigureMode);
                result.put("fileName", zipFile.getName());
                result.put("filePath", zipFile.getAbsolutePath());
                result.put("layoutJsonFileName", layoutJsonFile.getName());
                String taggedName = generateTaggedPdfIfEnabled(
                        sourceFile, layoutJsonFile, new File(searchablePdfDirPath), baseName, enableAccessiblePdf);
                if (taggedName != null) {
                    result.put("taggedPdfFileName", taggedName);
                } else if (enableAccessiblePdf) {
                    result.put("taggedPdfError", "ITextTaggedPDF generation failed");
                }
                usageLogService.logUsage(userId, originalFileName, "completed", filesize, null, "exportPageText");
            } catch (Exception e) {
                logger.warn("exportPageTextFromUpload: failed for {}: {}", originalFileName, e.getMessage());
                usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "exportPageText");
                result.put("error", "Failed: " + e.getMessage());
            }
            results.add(result);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("files", results);
        return response;
    }

    /**
     * When {@code enableAccessiblePdf} is true, writes {@code Tagged-&lt;base&gt;.pdf} from the
     * already-resolved layout JSON (no extra Azure calls).
     *
     * @return tagged file name when generation succeeds, otherwise {@code null}
     */
    private String generateTaggedPdfIfEnabled(File sourceFile, File layoutJsonFile, File searchablePdfDir,
                                              String baseName, boolean enableAccessiblePdf) throws IOException {
        if (!enableAccessiblePdf || sourceFile == null || layoutJsonFile == null) {
            return null;
        }
        searchablePdfDir.mkdirs();
        String taggedName = "Tagged-" + stripOcredPrefix(baseName) + ".pdf";
        File taggedFile = new File(searchablePdfDir, taggedName);
        boolean ok = ITextTaggedPDF.generate(sourceFile, layoutJsonFile, taggedFile);
        if (ok) {
            logger.info("exportPageText: wrote accessible PDF {}", taggedFile.getAbsolutePath());
            return taggedName;
        }
        logger.warn("exportPageText: ITextTaggedPDF failed for {}", sourceFile.getName());
        return null;
    }

    /**
     * Runs veraPDF PDF/UA-2 validation on each PDF in a project folder and writes
     * HTML reports to {@code accessibilityReports/} (filename suffix
     * {@code accessibility-report}, not before/after).
     */
    public String generateAccessibilityReportFromProject(String projectName, Integer userId, boolean forceRefresh) throws IOException {
        if (baseDir == null || baseDir.isEmpty()) {
            throw new IllegalStateException("doci.baseDIR is not configured in application.properties");
        }
        String projectPath = getProjectPath(userId, projectName);
        File projectDir = new File(projectPath);
        if (!projectDir.exists() || !projectDir.isDirectory()) {
            throw new IllegalArgumentException("Project folder does not exist: " + projectPath);
        }
        Path projectPathAbsolute = Paths.get(projectPath).toAbsolutePath().normalize();
        String reportDirPath = projectPathAbsolute + File.separator + ACCESSIBILITY_REPORTS_DIR + File.separator;
        File reportDir = new File(reportDirPath);
        reportDir.mkdirs();

        List<File> sourceFiles = DocIntelligence.LoadProjectFiles(projectPathAbsolute.toString());
        if (sourceFiles == null) sourceFiles = new ArrayList<>();
        logger.info("generateAccessibilityReportFromProject: projectPath={}, found {} source file(s)",
                projectPathAbsolute, sourceFiles.size());
        StringBuilder returnMessage = new StringBuilder();

        for (File sourceFile : sourceFiles) {
            String fileName = sourceFile.getName();
            if (!isPdfFile(fileName)) continue;
            String reportName = accessibilityReportFileName(fileName);
            File expectedReport = new File(reportDir, reportName);
            if (!forceRefresh && expectedReport.isFile()) {
                returnMessage.append("Skip ").append(fileName).append(": report exists. ");
                continue;
            }
            try {
                File written = VeraPDFReporter.generateReport(sourceFile, reportDir, ACCESSIBILITY_REPORT_SUFFIX);
                if (written != null && written.isFile()) {
                    usageLogService.logUsage(userId, sourceFile.getName(), "completed", sourceFile.length(),
                            projectName, "generateAccessibilityReport");
                    returnMessage.append("Report ").append(fileName).append(" → ").append(reportName).append(". ");
                } else {
                    usageLogService.logUsage(userId, sourceFile.getName(), "failed", sourceFile.length(),
                            projectName, "generateAccessibilityReport");
                    returnMessage.append("Failed ").append(fileName).append(": veraPDF report failed. ");
                }
            } catch (Exception e) {
                logger.warn("generateAccessibilityReportFromProject: failed for {}: {}", fileName, e.getMessage());
                usageLogService.logUsage(userId, sourceFile.getName(), "failed", sourceFile.length(),
                        projectName, "generateAccessibilityReport");
                returnMessage.append("Failed ").append(fileName).append(": ").append(e.getMessage()).append(". ");
            }
        }
        return returnMessage.toString().trim();
    }

    /**
     * Upload flow: saves PDFs under the user directory, then runs veraPDF PDF/UA-2
     * validation and writes HTML reports to {@code accessibilityReports/}.
     */
    public Map<String, Object> generateAccessibilityReportFromUpload(MultipartFile[] files, Integer userId, boolean forceRefresh) throws IOException {
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("No files provided");
        }
        String userDirPath = Paths.get(getUserDir(userId)).toAbsolutePath().normalize().toString();
        if (!userDirPath.endsWith(File.separator)) {
            userDirPath = userDirPath + File.separator;
        }
        String reportDirPath = userDirPath + ACCESSIBILITY_REPORTS_DIR + File.separator;
        File reportDir = new File(reportDirPath);
        reportDir.mkdirs();

        logger.info("generateAccessibilityReportFromUpload: userDir={}, reportDir={}, forceRefresh={}",
                userDirPath, reportDirPath, forceRefresh);
        List<Map<String, String>> results = new ArrayList<>();
        for (MultipartFile file : files) {
            if (file.isEmpty()) continue;
            String originalFileName = file.getOriginalFilename();
            if (originalFileName == null || originalFileName.isEmpty()) continue;
            if (!isPdfFile(originalFileName)) {
                Map<String, String> skip = new LinkedHashMap<>();
                skip.put("originalName", originalFileName);
                skip.put("error", "Only PDF files are supported");
                results.add(skip);
                continue;
            }

            long filesize = file.getSize();
            Map<String, String> result = new LinkedHashMap<>();
            result.put("originalName", originalFileName);
            String reportName = accessibilityReportFileName(originalFileName);

            try {
                File sourceFile = new File(userDirPath + originalFileName);
                try (FileOutputStream fos = new FileOutputStream(sourceFile)) {
                    fos.write(file.getBytes());
                }
                File expectedReport = new File(reportDir, reportName);
                if (!forceRefresh && expectedReport.isFile()) {
                    usageLogService.logUsage(userId, originalFileName, "completed", filesize, null, "generateAccessibilityReport");
                    result.put("fileName", reportName);
                    result.put("filePath", expectedReport.getAbsolutePath());
                    result.put("message", "Report already exists (skipped)");
                    results.add(result);
                    continue;
                }
                File written = VeraPDFReporter.generateReport(sourceFile, reportDir, ACCESSIBILITY_REPORT_SUFFIX);
                if (written != null && written.isFile()) {
                    usageLogService.logUsage(userId, originalFileName, "completed", filesize, null, "generateAccessibilityReport");
                    result.put("fileName", reportName);
                    result.put("filePath", written.getAbsolutePath());
                } else {
                    usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "generateAccessibilityReport");
                    result.put("error", "veraPDF report failed");
                }
            } catch (Exception e) {
                logger.warn("generateAccessibilityReportFromUpload: failed for {}: {}", originalFileName, e.getMessage());
                usageLogService.logUsage(userId, originalFileName, "failed", filesize, null, "generateAccessibilityReport");
                result.put("error", "Failed: " + e.getMessage());
            }
            results.add(result);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("files", results);
        return response;
    }

    private static boolean isPdfFile(String fileName) {
        return fileName != null && fileName.toLowerCase().endsWith(".pdf");
    }

    private static String accessibilityReportFileName(String pdfFileName) {
        int lastDot = pdfFileName.lastIndexOf('.');
        String baseName = (lastDot > 0) ? pdfFileName.substring(0, lastDot) : pdfFileName;
        return stripOcredPrefix(baseName) + "-" + ACCESSIBILITY_REPORT_SUFFIX + ".html";
    }

    /** Services the runPipeline service may execute, in execution order. */
    public static final List<String> PIPELINE_SERVICE_ORDER = List.of(
            "detectDigitalBorn", "getSearchablePDF", "taggingPdf", "generateAccessibilityReport");

    /**
     * Runs the selected services in pipeline order over a project folder or uploaded
     * files: detectDigitalBorn → getSearchablePDF → taggingPdf →
     * generateAccessibilityReport.  When digital-born detection is selected and
     * {@code ocrDigitalBorn} is false, digital-born PDFs skip the searchable-PDF (OCR)
     * step.  The accessibility report runs on the tagged PDFs when the tagging step
     * produced them, otherwise on the source PDFs.
     * <p>
     * When both {@code getSearchablePDF} and {@code taggingPdf} are selected, Azure
     * layout is resolved once per source during the OCR step and reused for tagging
     * (including under {@code forceRefresh}), so layout is not fetched twice.
     */
    public Map<String, Object> runPipeline(List<String> services, String projectName, MultipartFile[] files,
                                           boolean ocrDigitalBorn, boolean forceRefresh, Integer userId) throws IOException {
        return runPipeline(services, projectName, files, ocrDigitalBorn, forceRefresh, false, false, null, null, userId);
    }

    public Map<String, Object> runPipeline(List<String> services, String projectName, MultipartFile[] files,
                                           boolean ocrDigitalBorn, boolean forceRefresh, boolean enableFormulas,
                                           Integer userId) throws IOException {
        return runPipeline(services, projectName, files, ocrDigitalBorn, forceRefresh, enableFormulas, false, null, null, userId);
    }

    public Map<String, Object> runPipeline(List<String> services, String projectName, MultipartFile[] files,
                                           boolean ocrDigitalBorn, boolean forceRefresh, boolean enableFormulas,
                                           boolean enableAltText, String altTextProvider, String altTextModel,
                                           Integer userId) throws IOException {
        List<String> steps = services == null ? List.of()
                : PIPELINE_SERVICE_ORDER.stream().filter(services::contains).collect(Collectors.toList());
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("No valid pipeline services selected. Allowed: " + PIPELINE_SERVICE_ORDER);
        }

        boolean projectMode = projectName != null && !projectName.isBlank();
        String proj = projectMode ? projectName.trim() : null;
        String rootDirPath;
        List<File> sourceFiles;
        if (projectMode) {
            String projectPath = getProjectPath(userId, proj);
            File projectDir = new File(projectPath);
            if (!projectDir.exists() || !projectDir.isDirectory()) {
                throw new IllegalArgumentException("Project folder does not exist: " + projectPath);
            }
            rootDirPath = Paths.get(projectPath).toAbsolutePath().normalize().toString();
            sourceFiles = DocIntelligence.LoadProjectFiles(rootDirPath);
            if (sourceFiles == null) sourceFiles = new ArrayList<>();
        } else {
            if (files == null || files.length == 0) {
                throw new IllegalArgumentException("Provide either projectName or files for the pipeline");
            }
            rootDirPath = Paths.get(getUserDir(userId)).toAbsolutePath().normalize().toString();
            new File(rootDirPath).mkdirs();
            sourceFiles = new ArrayList<>();
            for (MultipartFile mf : files) {
                if (mf == null || mf.isEmpty()) continue;
                String originalFileName = mf.getOriginalFilename();
                if (originalFileName == null || originalFileName.isBlank()) continue;
                File dest = new File(rootDirPath + File.separator + originalFileName);
                try (FileOutputStream fos = new FileOutputStream(dest)) {
                    fos.write(mf.getBytes());
                }
                sourceFiles.add(dest);
            }
        }
        if (!rootDirPath.endsWith(File.separator)) rootDirPath = rootDirPath + File.separator;
        if (sourceFiles.isEmpty()) {
            throw new IllegalArgumentException(projectMode
                    ? "No supported files found in project folder"
                    : "No non-empty files uploaded");
        }

        String layoutJsonDirPath = rootDirPath + "layoutJson" + File.separator;
        String searchablePdfDirPath = rootDirPath + "searchablePDF" + File.separator;
        logger.info("runPipeline: steps={}, mode={}, root={}, {} source file(s), ocrDigitalBorn={}, forceRefresh={}, enableFormulas={}, enableAltText={}",
                steps, projectMode ? "project" : "upload", rootDirPath, sourceFiles.size(), ocrDigitalBorn, forceRefresh, enableFormulas, enableAltText);

        List<Map<String, String>> results = new ArrayList<>();
        Map<String, Boolean> digitalBornByName = null;
        // Layout JSON resolved during getSearchablePDF — reused by taggingPdf so Azure
        // layout is called at most once per source when both steps run in this pipeline.
        Map<String, File> layoutJsonFromOcrStep = new HashMap<>();

        if (steps.contains("detectDigitalBorn")) {
            List<File> pdfs = sourceFiles.stream().filter(f -> isPdfFile(f.getName())).collect(Collectors.toList());
            File outCsv = new File(rootDirPath, "digital_born_report.csv");
            digitalBornByName = writeDigitalBornReportWithMap(pdfs.toArray(new File[0]), outCsv, userId, proj);
            Map<String, String> entry = new LinkedHashMap<>();
            entry.put("step", "detectDigitalBorn");
            entry.put("fileName", outCsv.getName());
            entry.put("filePath", outCsv.getAbsolutePath());
            entry.put("message", pdfs.size() + " PDF(s) inspected, "
                    + digitalBornByName.values().stream().filter(Boolean::booleanValue).count() + " digital-born");
            results.add(entry);
        }

        if (steps.contains("getSearchablePDF")) {
            new File(searchablePdfDirPath).mkdirs();
            for (File sourceFile : sourceFiles) {
                String fileName = sourceFile.getName();
                Map<String, String> entry = new LinkedHashMap<>();
                entry.put("step", "getSearchablePDF");
                entry.put("originalName", fileName);
                if (digitalBornByName != null && Boolean.TRUE.equals(digitalBornByName.get(fileName)) && !ocrDigitalBorn) {
                    entry.put("message", "Skipped OCR: digital-born");
                    results.add(entry);
                    continue;
                }
                int lastDot = fileName.lastIndexOf('.');
                String baseName = (lastDot > 0) ? fileName.substring(0, lastDot) : fileName;
                String outputName = "OCRed-" + baseName + ".pdf";
                File outputFile = new File(searchablePdfDirPath + outputName);
                if (!forceRefresh && outputFile.isFile()) {
                    entry.put("fileName", outputName);
                    entry.put("filePath", outputFile.getAbsolutePath());
                    entry.put("message", "Already exists (skipped)");
                    results.add(entry);
                    continue;
                }
                try {
                    File layoutJsonFile = resolvePreferredLayoutJsonForSearchablePdf(
                            sourceFile, layoutJsonDirPath, proj, userId, forceRefresh, enableFormulas);
                    if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
                        usageLogService.logUsage(userId, fileName, "failed", sourceFile.length(), proj, "getSearchablePDF");
                        entry.put("error", "Could not get layout JSON");
                        results.add(entry);
                        continue;
                    }
                    layoutJsonFromOcrStep.put(sourceFile.getAbsolutePath(), layoutJsonFile);
                    boolean ok = GenerateSearchablePDF.generate(sourceFile, layoutJsonFile, outputFile);
                    if (ok) {
                        usageLogService.logUsage(userId, fileName, "completed", sourceFile.length(), proj, "getSearchablePDF");
                        entry.put("fileName", outputName);
                        entry.put("filePath", outputFile.getAbsolutePath());
                    } else {
                        usageLogService.logUsage(userId, fileName, "failed", sourceFile.length(), proj, "getSearchablePDF");
                        entry.put("error", "GenerateSearchablePDF failed");
                    }
                } catch (Exception e) {
                    logger.warn("runPipeline getSearchablePDF: failed for {}: {}", fileName, e.getMessage());
                    usageLogService.logUsage(userId, fileName, "failed", sourceFile.length(), proj, "getSearchablePDF");
                    entry.put("error", "Failed: " + e.getMessage());
                }
                results.add(entry);
            }
        }

        List<File> taggedOutputs = new ArrayList<>();
        if (steps.contains("taggingPdf")) {
            new File(searchablePdfDirPath).mkdirs();
            for (File sourceFile : sourceFiles) {
                String fileName = sourceFile.getName();
                int lastDot = fileName.lastIndexOf('.');
                String baseName = (lastDot > 0) ? fileName.substring(0, lastDot) : fileName;
                String taggedName = "Tagged-" + stripOcredPrefix(baseName) + ".pdf";
                Map<String, String> entry = new LinkedHashMap<>();
                entry.put("step", "taggingPdf");
                entry.put("originalName", fileName);
                File tagSource = resolvePipelineTaggingSource(sourceFile, searchablePdfDirPath);
                try {
                    File layoutJsonFile = layoutJsonFromOcrStep.get(sourceFile.getAbsolutePath());
                    if (layoutJsonFile != null && layoutJsonFile.isFile() && layoutJsonFile.length() > 0) {
                        // Same pipeline run already refreshed/resolved layout for OCR — do not
                        // forceRefresh again (that would delete cache and re-call Azure).
                        logger.info("runPipeline taggingPdf: reusing layout JSON from OCR step for {}: {}",
                                fileName, layoutJsonFile.getName());
                    } else {
                        layoutJsonFile = resolveLayoutJsonForTagging(
                                sourceFile, layoutJsonDirPath, proj, userId, forceRefresh, enableFormulas);
                    }
                    if (layoutJsonFile == null || !layoutJsonFile.isFile()) {
                        usageLogService.logUsage(userId, fileName, "failed", sourceFile.length(), proj, "taggingPdf");
                        entry.put("error", "Could not get layout JSON");
                        results.add(entry);
                        continue;
                    }
                    // Generate figure alt text via configured vision LLM (best-effort) before tagging.
                    try {
                        layoutJsonAltTextService.enhanceLayoutJsonWithAltTextIfPossible(
                                tagSource, layoutJsonFile, layoutJsonFile.getParentFile(),
                                forceRefresh, enableAltText, altTextProvider, altTextModel);
                    } catch (Exception altEx) {
                        logger.warn("Alt-text enhancement failed for {}; continuing tagging without it: {}",
                                fileName, altEx.getMessage());
                    }
                    File taggedFile = new File(searchablePdfDirPath, taggedName);
                    boolean taggedOk = ITextTaggedPDF.generate(tagSource, layoutJsonFile, taggedFile);
                    if (taggedOk) {
                        usageLogService.logUsage(userId, fileName, "completed", sourceFile.length(), proj, "taggingPdf");
                        entry.put("fileName", taggedName);
                        entry.put("filePath", taggedFile.getAbsolutePath());
                        taggedOutputs.add(taggedFile);
                    } else {
                        usageLogService.logUsage(userId, fileName, "failed", sourceFile.length(), proj, "taggingPdf");
                        entry.put("error", "ITextTaggedPDF generation failed");
                    }
                } catch (Exception e) {
                    logger.warn("runPipeline taggingPdf: failed for {}: {}", fileName, e.getMessage());
                    usageLogService.logUsage(userId, fileName, "failed", sourceFile.length(), proj, "taggingPdf");
                    entry.put("error", "Failed: " + e.getMessage());
                }
                results.add(entry);
            }
        }

        if (steps.contains("generateAccessibilityReport")) {
            File reportDir = new File(rootDirPath + ACCESSIBILITY_REPORTS_DIR + File.separator);
            reportDir.mkdirs();
            List<File> reportTargets;
            if (!taggedOutputs.isEmpty()) {
                reportTargets = taggedOutputs;
            } else if (steps.contains("getSearchablePDF")) {
                reportTargets = sourceFiles.stream()
                        .map(f -> resolvePipelineTaggingSource(f, searchablePdfDirPath))
                        .filter(f -> isPdfFile(f.getName()))
                        .collect(Collectors.toList());
            } else {
                reportTargets = sourceFiles.stream()
                        .filter(f -> isPdfFile(f.getName()))
                        .collect(Collectors.toList());
            }
            for (File pdf : reportTargets) {
                String fileName = pdf.getName();
                // Matches VeraPDFReporter's own output naming: <stem>-<suffix>.html
                String reportName = fileName.replaceAll("(?i)\\.pdf$", "") + "-" + ACCESSIBILITY_REPORT_SUFFIX + ".html";
                Map<String, String> entry = new LinkedHashMap<>();
                entry.put("step", "generateAccessibilityReport");
                entry.put("originalName", fileName);
                try {
                    File expectedReport = new File(reportDir, reportName);
                    if (!forceRefresh && expectedReport.isFile()) {
                        usageLogService.logUsage(userId, fileName, "completed", pdf.length(), proj, "generateAccessibilityReport");
                        entry.put("fileName", reportName);
                        entry.put("filePath", expectedReport.getAbsolutePath());
                        entry.put("message", "Report already exists (skipped)");
                        results.add(entry);
                        continue;
                    }
                    File written = VeraPDFReporter.generateReport(pdf, reportDir, ACCESSIBILITY_REPORT_SUFFIX);
                    if (written != null && written.isFile()) {
                        usageLogService.logUsage(userId, fileName, "completed", pdf.length(), proj, "generateAccessibilityReport");
                        entry.put("fileName", written.getName());
                        entry.put("filePath", written.getAbsolutePath());
                    } else {
                        usageLogService.logUsage(userId, fileName, "failed", pdf.length(), proj, "generateAccessibilityReport");
                        entry.put("error", "veraPDF report failed");
                    }
                } catch (Exception e) {
                    logger.warn("runPipeline generateAccessibilityReport: failed for {}: {}", fileName, e.getMessage());
                    usageLogService.logUsage(userId, fileName, "failed", pdf.length(), proj, "generateAccessibilityReport");
                    entry.put("error", "Failed: " + e.getMessage());
                }
                results.add(entry);
            }
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("files", results);
        return response;
    }

    /**
     * Gets a file from user's directory for download.
     * For getSearchablePDF upload mode: projectName and subdir are null (defaults to searchablePDF/).
     * For project-based: projectName and subdir (searchablePDF, AzureSearchablePDF, json, layoutJson) specify path.
     */
    public File getDownloadFile(Integer userId, String fileName, String projectName, String subdir) {
        String userDir = getUserDir(userId);
        String base;
        if (projectName == null || projectName.isBlank()) {
            String uploadSubdir = (subdir != null && !subdir.isBlank()) ? subdir.replace("..", "").trim() : "searchablePDF";
            if ("original".equals(uploadSubdir)) {
                // Original uploads live directly under username folder (no subdir)
                base = userDir;
            } else if (DIGITAL_BORN_REPORTS_SUBDIR.equals(uploadSubdir)) {
                base = userDir;
            } else {
                if (!"searchablePDF".equals(uploadSubdir) && !"layoutJson".equals(uploadSubdir)
                        && !ACCESSIBILITY_REPORTS_DIR.equals(uploadSubdir) && !PAGE_TEXT_DIR.equals(uploadSubdir)) {
                    uploadSubdir = "searchablePDF";
                }
                base = userDir + uploadSubdir + File.separator;
            }
        } else {
            String safeProject = projectName.replace("..", "").trim();
            String safeSubdir = (subdir != null && !subdir.isBlank()) ? subdir.replace("..", "").trim() : "searchablePDF";
            if (!"searchablePDF".equals(safeSubdir) && !"AzureSearchablePDF".equals(safeSubdir) && !"json".equals(safeSubdir)
                    && !"layoutJson".equals(safeSubdir) && !ACCESSIBILITY_REPORTS_DIR.equals(safeSubdir)
                    && !DIGITAL_BORN_REPORTS_SUBDIR.equals(safeSubdir) && !PAGE_TEXT_DIR.equals(safeSubdir)) {
                safeSubdir = "searchablePDF";
            }
            if (DIGITAL_BORN_REPORTS_SUBDIR.equals(safeSubdir)) {
                base = userDir + "projects" + File.separator + safeProject + File.separator;
            } else {
                base = userDir + "projects" + File.separator + safeProject + File.separator + safeSubdir + File.separator;
            }
        }
        String fileNameSafe = fileName.replace("..", "").replace(File.separator, "");
        String filePath = base + fileNameSafe;
        File file = new File(filePath);
        if (file.exists() && file.isFile()) {
            try {
                Path userDirPath = Paths.get(userDir).toAbsolutePath().normalize();
                Path filePathNormalized = file.toPath().toAbsolutePath().normalize();
                if (filePathNormalized.startsWith(userDirPath)) {
                    return file;
                }
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    /**
     * Resolves a PDF to show beside layout JSON.
     * <p>
     * Layout JSON is always keyed by the <em>source</em> name ({@code foo.pdf.json}),
     * while optional AURA searchable output is {@code OCRed-foo.pdf} and tagged
     * output is {@code Tagged-foo.pdf}. Tries, in order:
     * <ol>
     *   <li>exact {@code fileName}</li>
     *   <li>with / without {@code OCRed-} prefix</li>
     *   <li>{@code searchablePDF/} (OCRed- or exact)</li>
     *   <li>{@code Tagged-} sibling under {@code searchablePDF/}</li>
     * </ol>
     * Project mode looks under {@code projects/&lt;project&gt;/} first, then that
     * project's {@code searchablePDF/}.
     */
    public File getOriginalFileForLayout(Integer userId, String fileName, String projectName) {
        String userDir = getUserDir(userId);
        Path userDirPath;
        try {
            userDirPath = Paths.get(userDir).toAbsolutePath().normalize();
        } catch (Exception e) {
            return null;
        }
        String fileNameSafe = fileName.replace("..", "").replace(File.separator, "");
        if (fileNameSafe.isBlank()) return null;

        for (String candidate : originalPdfNameCandidates(fileNameSafe)) {
            File found = null;
            if (projectName != null && !projectName.isBlank()) {
                String safeProject = projectName.replace("..", "").trim();
                String projBase = userDir + "projects" + File.separator + safeProject + File.separator;
                found = firstExistingUnderUser(userDirPath,
                        new File(projBase + candidate),
                        new File(projBase + "searchablePDF" + File.separator + candidate));
            }
            if (found == null) {
                found = firstExistingUnderUser(userDirPath,
                        new File(userDir + candidate),
                        new File(userDir + "searchablePDF" + File.separator + candidate));
            }
            if (found != null) return found;
        }
        return null;
    }

    /**
     * Name variants for layout-viz / original-PDF lookup so tagging-only (source
     * name) and searchable-OCR ({@code OCRed-} prefix) both resolve.
     */
    static List<String> originalPdfNameCandidates(String fileName) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (fileName == null || fileName.isBlank()) return List.of();
        names.add(fileName);

        String lower = fileName.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".pdf")) return new ArrayList<>(names);

        String stem = fileName.substring(0, fileName.length() - 4);
        String bare = stripOcredPrefix(stem);
        if (bare.startsWith("Tagged-")) {
            bare = bare.substring("Tagged-".length());
        }
        names.add(bare + ".pdf");
        names.add("OCRed-" + bare + ".pdf");
        names.add("Tagged-" + bare + ".pdf");
        return new ArrayList<>(names);
    }

    private static File firstExistingUnderUser(Path userDirPath, File... files) {
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            try {
                Path p = f.toPath().toAbsolutePath().normalize();
                if (p.startsWith(userDirPath)) return f;
            } catch (Exception ignored) {
                // try next
            }
        }
        return null;
    }

    /** Convenience: get file from user's searchablePDF dir (getSearchablePDF upload mode). */
    public File getDownloadFile(Integer userId, String fileName) {
        return getDownloadFile(userId, fileName, null, null);
    }

    /**
     * Creates a zip file containing multiple files from the user's directory.
     * Returns the zip file, or null if any file is invalid or error occurs.
     */
    public File createZipFile(Integer userId, List<Map<String, Object>> fileInfos) {
        if (fileInfos == null || fileInfos.isEmpty()) {
            return null;
        }

        String userDir = getUserDir(userId);
        Path userDirPath = Paths.get(userDir).toAbsolutePath().normalize();
        File tempDir = new File(System.getProperty("java.io.tmpdir"));
        String zipFileName = "downloads_" + UUID.randomUUID().toString() + ".zip";
        File zipFile = new File(tempDir, zipFileName);

        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            for (Map<String, Object> fileInfo : fileInfos) {
                String fileName = (String) fileInfo.get("fileName");
                String projectName = (String) fileInfo.get("projectName");
                String subdir = (String) fileInfo.get("subdir");

                if (fileName == null || fileName.isBlank()) {
                    continue;
                }

                File file = getDownloadFile(userId, fileName, projectName, subdir);
                if (file == null || !file.exists() || !file.isFile()) {
                    continue;
                }

                // Security check: ensure file is within user's directory
                Path filePathNormalized = file.toPath().toAbsolutePath().normalize();
                if (!filePathNormalized.startsWith(userDirPath)) {
                    continue;
                }

                // Create zip entry with a safe name (include project/subdir in path if applicable)
                String zipEntryName = fileName;
                if (projectName != null && !projectName.isBlank()) {
                    String safeProject = projectName.replace("..", "").replace("/", "_").replace("\\", "_");
                    String safeSubdir = (subdir != null && !subdir.isBlank()) ? subdir.replace("..", "").replace("/", "_").replace("\\", "_") : "";
                    if (!safeSubdir.isEmpty()) {
                        zipEntryName = safeProject + "/" + safeSubdir + "/" + fileName;
                    } else {
                        zipEntryName = safeProject + "/" + fileName;
                    }
                }

                ZipEntry entry = new ZipEntry(zipEntryName);
                entry.setSize(file.length());
                zos.putNextEntry(entry);

                try (FileInputStream fis = new FileInputStream(file)) {
                    byte[] buffer = new byte[8192];
                    int len;
                    while ((len = fis.read(buffer)) > 0) {
                        zos.write(buffer, 0, len);
                    }
                }
                zos.closeEntry();
            }
        } catch (IOException e) {
            logger.error("Failed to create zip file", e);
            if (zipFile.exists()) {
                zipFile.delete();
            }
            return null;
        }

        return zipFile.exists() && zipFile.length() > 0 ? zipFile : null;
    }

    /**
     * Deletes a file from user's directory. Returns true if deleted, false if not found or error.
     */
    public boolean deleteFile(Integer userId, String fileName, String projectName, String subdir) {
        File file = getDownloadFile(userId, fileName, projectName, subdir);
        if (file == null || !file.exists()) {
            return false;
        }
        try {
            // Security check: ensure file is within user's directory
            Path userDirPath = Paths.get(getUserDir(userId)).toAbsolutePath().normalize();
            Path filePathNormalized = file.toPath().toAbsolutePath().normalize();
            if (!filePathNormalized.startsWith(userDirPath)) {
                return false;
            }
            return file.delete();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Lists user's downloadable outputs, organized by service and project.
     * Structure: { byService: { getSearchablePDF: { upload: { files: [...] }, project1: { files: [...] }, ... }, ... } }
     */
    public Map<String, Object> listUserDownloads(Integer userId) {
        String userDir = getUserDir(userId);
        File userDirFile = new File(userDir);
        Map<String, Object> byService = new LinkedHashMap<>();

        // getSearchablePDF upload mode: user/searchablePDF/ (non-Tagged PDFs)
        Map<String, Map<String, List<Map<String, Object>>>> getSearchablePdfByProject = new LinkedHashMap<>();
        Map<String, Map<String, List<Map<String, Object>>>> generateAccessibilityReportByProject = new LinkedHashMap<>();
        List<Map<String, Object>> uploadSpdf = new ArrayList<>();
        File spdfDir = new File(userDir + "searchablePDF" + File.separator);
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
        List<Map<String, Object>> taggingPdfUser = new ArrayList<>();
        if (spdfDir.isDirectory()) {
            File[] pdfs = spdfDir.listFiles((d, n) -> n != null && n.toLowerCase().endsWith(".pdf"));
            if (pdfs != null) {
                for (File f : pdfs) {
                    String nm = f.getName();
                    if (nm.startsWith("Tagged-")) {
                        Map<String, Object> tm = new LinkedHashMap<>();
                        tm.put("fileName", nm);
                        tm.put("downloadUrl", "/download/" + nm);
                        tm.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                        taggingPdfUser.add(tm);
                        continue;
                    }
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("fileName", nm);
                    m.put("downloadUrl", "/download/" + nm);
                    m.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                    uploadSpdf.add(m);
                }
            }
        }
        if (!uploadSpdf.isEmpty()) {
            getSearchablePdfByProject.put("upload", Map.of("files", uploadSpdf));
        }

        // generateAccessibilityReport upload mode: user/accessibilityReports/
        List<Map<String, Object>> uploadAccessibilityReports = new ArrayList<>();
        File accessibilityReportsDir = new File(userDir + ACCESSIBILITY_REPORTS_DIR + File.separator);
        if (accessibilityReportsDir.isDirectory()) {
            File[] htmls = accessibilityReportsDir.listFiles((d, n) -> n != null && n.toLowerCase().endsWith(".html"));
            if (htmls != null) {
                for (File f : htmls) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("fileName", f.getName());
                    m.put("downloadUrl", "/download/accessibilityReports/" + f.getName());
                    m.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                    uploadAccessibilityReports.add(m);
                }
            }
        }
        if (!uploadAccessibilityReports.isEmpty()) {
            generateAccessibilityReportByProject.put("upload", Map.of("files", uploadAccessibilityReports));
        }

        Map<String, Map<String, List<Map<String, Object>>>> detectDigitalBornByProject = new LinkedHashMap<>();
        List<Map<String, Object>> uploadDigitalBorn = new ArrayList<>();
        File uploadDigitalBornCsv = new File(userDir + DIGITAL_BORN_REPORT_FILENAME);
        if (uploadDigitalBornCsv.isFile()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("fileName", DIGITAL_BORN_REPORT_FILENAME);
            m.put("downloadUrl", "/download/" + DIGITAL_BORN_REPORTS_SUBDIR + "/" + DIGITAL_BORN_REPORT_FILENAME);
            m.put("generatedDate", formatter.format(Instant.ofEpochMilli(uploadDigitalBornCsv.lastModified())));
            uploadDigitalBorn.add(m);
        }
        if (!uploadDigitalBorn.isEmpty()) {
            detectDigitalBornByProject.put("upload", Map.of("files", uploadDigitalBorn));
        }

        Map<String, Map<String, List<Map<String, Object>>>> taggingPdfByProject = new LinkedHashMap<>();
        if (!taggingPdfUser.isEmpty()) {
            taggingPdfByProject.put("upload", Map.of("files", taggingPdfUser));
        }

        Map<String, Map<String, List<Map<String, Object>>>> exportPageTextByProject = new LinkedHashMap<>();
        List<Map<String, Object>> uploadPageText = new ArrayList<>();
        File pageTextDir = new File(userDir + PAGE_TEXT_DIR + File.separator);
        if (pageTextDir.isDirectory()) {
            File[] zips = pageTextDir.listFiles((d, n) -> n != null && n.toLowerCase(Locale.ROOT).endsWith("-page-text.zip"));
            if (zips != null) {
                for (File f : zips) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("fileName", f.getName());
                    m.put("downloadUrl", "/download/pageText/" + f.getName());
                    m.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                    uploadPageText.add(m);
                }
            }
        }
        if (!uploadPageText.isEmpty()) {
            exportPageTextByProject.put("upload", Map.of("files", uploadPageText));
        }

        // getLayoutJson: user/layoutJson/ (upload) and user/projects/*/layoutJson/
        Map<String, Map<String, List<Map<String, Object>>>> getLayoutJsonByProject = new LinkedHashMap<>();
        List<Map<String, Object>> uploadLayout = new ArrayList<>();
        File layoutDir = new File(userDir + "layoutJson" + File.separator);
        if (layoutDir.isDirectory()) {
            File[] jsons = layoutDir.listFiles((d, n) -> isLayoutJsonDownloadCandidate(n));
            if (jsons != null) {
                for (File f : jsons) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("fileName", f.getName());
                    m.put("downloadUrl", "/download/layoutJson/" + f.getName());
                    m.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                    uploadLayout.add(m);
                }
            }
        }
        if (!uploadLayout.isEmpty()) {
            getLayoutJsonByProject.put("upload", Map.of("files", uploadLayout));
        }

        // Project-based: user/projects/projectname/searchablePDF, AzureSearchablePDF, json, layoutJson
        File projectsDir = new File(userDir + "projects" + File.separator);
        if (projectsDir.isDirectory()) {
            File[] projects = projectsDir.listFiles(File::isDirectory);
            if (projects != null) {
                Map<String, Map<String, List<Map<String, Object>>>> getAzureSearchablePDF = new LinkedHashMap<>();
                Map<String, Map<String, List<Map<String, Object>>>> getOCR = new LinkedHashMap<>();

                for (File projDir : projects) {
                    String projName = projDir.getName();

                    File projSpdf = new File(projDir, "searchablePDF");
                    if (projSpdf.isDirectory()) {
                        List<Map<String, Object>> files = new ArrayList<>();
                        List<Map<String, Object>> taggedProjFiles = new ArrayList<>();
                        File[] pdfs = projSpdf.listFiles((d, n) -> n != null && n.toLowerCase().endsWith(".pdf"));
                        if (pdfs != null) {
                            for (File f : pdfs) {
                                String nm = f.getName();
                                if (nm.startsWith("Tagged-")) {
                                    Map<String, Object> tm = new LinkedHashMap<>();
                                    tm.put("fileName", nm);
                                    tm.put("downloadUrl", "/download/project/" + projName + "/searchablePDF/" + nm);
                                    tm.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                                    taggedProjFiles.add(tm);
                                    continue;
                                }
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("fileName", nm);
                                m.put("downloadUrl", "/download/project/" + projName + "/searchablePDF/" + nm);
                                m.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                                files.add(m);
                            }
                        }
                        if (!files.isEmpty()) {
                            getSearchablePdfByProject.put(projName, Map.of("files", files));
                        }
                        if (!taggedProjFiles.isEmpty()) {
                            taggingPdfByProject.put(projName, Map.of("files", taggedProjFiles));
                        }
                    }

                    File projPageText = new File(projDir, PAGE_TEXT_DIR);
                    if (projPageText.isDirectory()) {
                        List<Map<String, Object>> pageTextFiles = new ArrayList<>();
                        File[] zips = projPageText.listFiles((d, n) -> n != null && n.toLowerCase(Locale.ROOT).endsWith("-page-text.zip"));
                        if (zips != null) {
                            for (File f : zips) {
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("fileName", f.getName());
                                m.put("downloadUrl", "/download/project/" + projName + "/" + PAGE_TEXT_DIR + "/" + f.getName());
                                m.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                                pageTextFiles.add(m);
                            }
                        }
                        if (!pageTextFiles.isEmpty()) {
                            exportPageTextByProject.put(projName, Map.of("files", pageTextFiles));
                        }
                    }

                    File projAccessibilityReports = new File(projDir, ACCESSIBILITY_REPORTS_DIR);
                    if (projAccessibilityReports.isDirectory()) {
                        List<Map<String, Object>> reportFiles = new ArrayList<>();
                        File[] htmls = projAccessibilityReports.listFiles((d, n) -> n != null && n.toLowerCase().endsWith(".html"));
                        if (htmls != null) {
                            for (File f : htmls) {
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("fileName", f.getName());
                                m.put("downloadUrl", "/download/project/" + projName + "/" + ACCESSIBILITY_REPORTS_DIR + "/" + f.getName());
                                m.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                                reportFiles.add(m);
                            }
                        }
                        if (!reportFiles.isEmpty()) {
                            generateAccessibilityReportByProject.put(projName, Map.of("files", reportFiles));
                        }
                    }

                    File projDigitalBornCsv = new File(projDir, DIGITAL_BORN_REPORT_FILENAME);
                    if (projDigitalBornCsv.isFile()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("fileName", DIGITAL_BORN_REPORT_FILENAME);
                        m.put("downloadUrl", "/download/project/" + projName + "/" + DIGITAL_BORN_REPORTS_SUBDIR + "/" + DIGITAL_BORN_REPORT_FILENAME);
                        m.put("generatedDate", formatter.format(Instant.ofEpochMilli(projDigitalBornCsv.lastModified())));
                        detectDigitalBornByProject.put(projName, Map.of("files", List.of(m)));
                    }

                    File projAzureSpdf = new File(projDir, "AzureSearchablePDF");
                    if (projAzureSpdf.isDirectory()) {
                        List<Map<String, Object>> files = new ArrayList<>();
                        File[] pdfs = projAzureSpdf.listFiles((d, n) -> n != null && n.toLowerCase().endsWith(".pdf"));
                        if (pdfs != null) {
                            for (File f : pdfs) {
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("fileName", f.getName());
                                m.put("downloadUrl", "/download/project/" + projName + "/AzureSearchablePDF/" + f.getName());
                                m.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                                files.add(m);
                            }
                        }
                        if (!files.isEmpty()) {
                            getAzureSearchablePDF.put(projName, Map.of("files", files));
                        }
                    }

                    File projJson = new File(projDir, "json");
                    if (projJson.isDirectory()) {
                        List<Map<String, Object>> files = new ArrayList<>();
                        File[] jsons = projJson.listFiles((d, n) -> n != null && n.toLowerCase().endsWith(".json"));
                        if (jsons != null) {
                            for (File f : jsons) {
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("fileName", f.getName());
                                m.put("downloadUrl", "/download/project/" + projName + "/json/" + f.getName());
                                m.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                                files.add(m);
                            }
                        }
                        if (!files.isEmpty()) {
                            getOCR.put(projName, Map.of("files", files));
                        }
                    }

                    File projLayout = new File(projDir, "layoutJson");
                    if (projLayout.isDirectory()) {
                        List<Map<String, Object>> files = new ArrayList<>();
                        File[] jsons = projLayout.listFiles((d, n) -> isLayoutJsonDownloadCandidate(n));
                        if (jsons != null) {
                            for (File f : jsons) {
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("fileName", f.getName());
                                m.put("downloadUrl", "/download/project/" + projName + "/layoutJson/" + f.getName());
                                m.put("generatedDate", formatter.format(Instant.ofEpochMilli(f.lastModified())));
                                files.add(m);
                            }
                        }
                        if (!files.isEmpty()) {
                            getLayoutJsonByProject.put(projName, Map.of("files", files));
                        }
                    }
                }

                if (!getAzureSearchablePDF.isEmpty()) byService.put("getAzureSearchablePDF", getAzureSearchablePDF);
                if (!getOCR.isEmpty()) byService.put("getOCR", getOCR);
            }
        }

        if (!getSearchablePdfByProject.isEmpty()) {
            byService.put("getSearchablePDF", getSearchablePdfByProject);
        }

        if (!getLayoutJsonByProject.isEmpty()) {
            byService.put("getLayoutJson", getLayoutJsonByProject);
        }

        if (!taggingPdfByProject.isEmpty()) {
            byService.put("taggingPdf", taggingPdfByProject);
        }

        if (!exportPageTextByProject.isEmpty()) {
            byService.put("exportPageText", exportPageTextByProject);
        }

        if (!generateAccessibilityReportByProject.isEmpty()) {
            byService.put("generateAccessibilityReport", generateAccessibilityReportByProject);
        }

        if (!detectDigitalBornByProject.isEmpty()) {
            byService.put("detectDigitalBorn", detectDigitalBornByProject);
        }

        return Map.of("byService", byService);
    }

    /**
     * Layout Visualization / Downloads list only document layout JSON under {@code layoutJson/}.
     * Excludes formula-crop mapping sidecars and crop Mathpix caches ({@code *_formula_*}).
     */
    private static boolean isLayoutJsonDownloadCandidate(String fileName) {
        if (fileName == null || !fileName.toLowerCase(Locale.ROOT).endsWith(".json")) return false;
        if (fileName.endsWith(ExtractFormulaCropsFromLayoutJson.MAPPING_FILE_SUFFIX)) return false;
        return !fileName.contains("_formula_");
    }

    public String loadToDB(String projectName, Integer userId) throws SQLException {
        try{
            Connection conn = DBManager.getConnection(this.url, this.username, this.password);
            // Use username/projectname/ structure
            String projectPath = getProjectPath(userId, projectName);
            // find or save project first
            Project project = DBManager.findOrSaveProject(conn, projectName);
            int project_id = project.getId();

            // make sure there is a json folder under the project folder;
            String jsonPath = projectPath + File.separator + "json" + File.separator;
            File jd = new File(jsonPath);
            if (!jd.isDirectory()) {
                System.out.println("Can't find " + jsonPath);
                return "Can't load json files";
            }
            List<File> jsonFiles = LoadJsonFiles(jsonPath);
            for (File file : jsonFiles) {
                String jsonFileName = file.getName();
                String fileName = jsonFileName.substring(0, (jsonFileName.length()-5));
                long filesize = file.length();
                
                try {
                    // Path to JSON file from Azure Document Intelligence
                    String jsonFilePath = jsonPath + jsonFileName;
                    System.out.println(jsonFilePath);
                    FileInputStream jsonInputStream = new FileInputStream(jsonFilePath);
                    JsonReader jsonReader = JsonProviders.createReader(jsonInputStream);

                    AnalyzeResult analyzeOcrResult = AnalyzeResult.fromJson(jsonReader);
                    System.out.println("File Name: " + fileName);
                    Bitstream bitstream = DBManager.findOrSaveBitstream(conn, project_id, fileName);
                    int bitstream_id = bitstream.getId();

                    List<Rawdata> rawdataList = new ArrayList<Rawdata>();
                    analyzeOcrResult.getPages().forEach(documentPage -> {
                        int pageNum = documentPage.getPageNumber();
                        System.out.println("Page: " + pageNum);
                        StringBuffer pageText = new StringBuffer();

                        documentPage.getWords().forEach(documentWord ->
                                pageText.append(documentWord.getContent() + " "));
                        System.out.println("Text: " + pageText);
                        rawdataList.add(new Rawdata(bitstream_id, pageNum, pageText.toString()));
                    });
                    int count = DBManager.saveRawData(conn, rawdataList);
                    
                    // Log successful processing
                    usageLogService.logUsage(userId, fileName, "completed", filesize, projectName, "loadToDB");
                } catch (Exception e) {
                    // Log failed processing
                    usageLogService.logUsage(userId, fileName, "failed", filesize, projectName, "loadToDB");
                    e.printStackTrace();
                }
            }

            conn.close();
        } catch (SQLException e) {
            e.printStackTrace();
        }
        return "";
    }

    /**
     * Scans all PDFs under username/projects/{projectName}/ and writes a CSV report
     * to that same folder: digital_born_report.csv
     *
     * digital_born=true means the PDF likely has an existing text layer (extractable text).
     */
    public String generateDigitalBornCsv(String projectName, Integer userId) throws IOException {
        if (projectName == null || projectName.isBlank()) {
            throw new IllegalArgumentException("Project name required");
        }
        String projectPath = getProjectPath(userId, projectName);
        File projectDir = new File(projectPath);
        if (!projectDir.isDirectory()) {
            throw new IllegalArgumentException("Project folder does not exist: " + projectPath);
        }

        File[] pdfs = projectDir.listFiles((d, n) -> n != null && n.toLowerCase().endsWith(".pdf") && !n.contains(".."));
        if (pdfs == null) pdfs = new File[0];

        File outCsv = new File(projectDir, "digital_born_report.csv");
        return writeDigitalBornReport(pdfs, outCsv, userId, projectName);
    }

    /**
     * Upload flow: saves each PDF under username/, then writes digital_born_report.csv to that folder.
     */
    public String generateDigitalBornCsvFromUpload(MultipartFile[] files, Integer userId) throws IOException {
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("No files provided");
        }
        String userDir = getUserDir(userId);
        List<File> pdfs = new ArrayList<>();
        for (MultipartFile mf : files) {
            if (mf == null || mf.isEmpty()) continue;
            String originalFileName = mf.getOriginalFilename();
            if (originalFileName == null || originalFileName.isBlank()) continue;
            if (!originalFileName.toLowerCase().endsWith(".pdf")) {
                throw new IllegalArgumentException("Only PDF files are supported for detectDigitalBorn (got: " + originalFileName + ")");
            }
            File dest = new File(userDir + originalFileName);
            try (FileOutputStream fos = new FileOutputStream(dest)) {
                fos.write(mf.getBytes());
            }
            pdfs.add(dest);
        }
        if (pdfs.isEmpty()) {
            throw new IllegalArgumentException("At least one PDF file required");
        }
        File outCsv = new File(userDir, "digital_born_report.csv");
        return writeDigitalBornReport(pdfs.toArray(new File[0]), outCsv, userId, null);
    }

    private String writeDigitalBornReport(File[] pdfs, File outCsv, Integer userId, String projectName) throws IOException {
        writeDigitalBornReportWithMap(pdfs, outCsv, userId, projectName);
        return "Wrote " + outCsv.getAbsolutePath() + " (" + pdfs.length + " PDF(s))";
    }

    /** Writes digital-born CSV and returns filename → digital-born map for pipeline use. */
    private Map<String, Boolean> writeDigitalBornReportWithMap(File[] pdfs, File outCsv, Integer userId, String projectName) throws IOException {
        Map<String, Boolean> byName = new LinkedHashMap<>();
        try (var w = new java.io.BufferedWriter(new java.io.OutputStreamWriter(new java.io.FileOutputStream(outCsv), java.nio.charset.StandardCharsets.UTF_8))) {
            w.write("filename,digital_born,extracted_text_len,invisible_text_show_ratio\n");
            for (File pdf : pdfs) {
                long filesize = pdf.length();
                DigitalBornResult r = new DigitalBornResult(false, 0, 0d);
                try (PDDocument doc = PDDocument.load(pdf)) {
                    r = detectDigitalBorn(doc);
                } catch (Exception e) {
                    logger.warn("writeDigitalBornReport: failed to inspect {}: {}", pdf.getName(), e.getMessage());
                }
                byName.put(pdf.getName(), r.digitalBorn);
                w.write(csvEscape(pdf.getName()));
                w.write(",");
                w.write(r.digitalBorn ? "true" : "false");
                w.write(",");
                w.write(Integer.toString(r.extractedTextLen));
                w.write(",");
                w.write(String.format(java.util.Locale.ROOT, "%.4f", r.invisibleTextShowRatio));
                w.write("\n");
                usageLogService.logUsage(userId, pdf.getName(), "completed", filesize, projectName, "detectDigitalBorn");
            }
        }
        return byName;
    }

    /**
     * Visual source for tagged PDF generation. Prefer the original upload over
     * {@code OCRed-*} searchable PDFs: tagging already rebuilds an invisible text
     * layer from layout JSON, and OCRed files often add Standard-14 Courier that
     * forced full-page rasterization.
     */
    private File resolvePipelineTaggingSource(File sourceFile, String searchablePdfDirPath) {
        return sourceFile;
    }

    /**
     * Heuristic:
     * - If we can extract meaningful text AND most text-show ops are visible (Tr != 3), then digital-born.
     * - If extracted text exists but most text-show ops are invisible (Tr == 3), treat as OCR-layered scan (NOT digital-born).
     */
    private DigitalBornResult detectDigitalBorn(PDDocument doc) throws IOException {
        int pageCount = doc.getNumberOfPages();
        int endPage = Math.min(2, Math.max(1, pageCount));

        // 1) Extract text length (quick)
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setSortByPosition(true);
        stripper.setStartPage(1);
        stripper.setEndPage(endPage);
        String txt = stripper.getText(doc);
        int textLen = 0;
        if (txt != null) {
            textLen = txt.replaceAll("\\s+", "").length();
        }

        // 2) Inspect content stream for invisible OCR text (Tr = 3)
        TextShowStats stats = computeTextShowStats(doc, endPage);
        double invisibleRatio = stats.totalShows > 0 ? ((double) stats.invisibleShows / (double) stats.totalShows) : 0d;

        boolean hasMeaningfulText = textLen > 50;
        // If most shows are invisible, it's likely a hidden OCR layer on top of a scan.
        boolean looksLikeHiddenOcrLayer = stats.totalShows >= 10 && invisibleRatio >= 0.50d;

        boolean digitalBorn = hasMeaningfulText && !looksLikeHiddenOcrLayer;
        return new DigitalBornResult(digitalBorn, textLen, invisibleRatio);
    }

    private TextShowStats computeTextShowStats(PDDocument doc, int endPage) throws IOException {
        TextShowStats out = new TextShowStats();
        PDPageTree pages = doc.getPages();
        for (int i = 0; i < Math.min(endPage, doc.getNumberOfPages()); i++) {
            PDPage page = pages.get(i);
            if (page == null) continue;
            PDFStreamParser parser = new PDFStreamParser(page);
            parser.parse();
            List<Object> tokens = parser.getTokens();

            // Track text rendering mode (Tr). Default is 0.
            int tr = 0;
            List<COSBase> operands = new java.util.ArrayList<>();
            for (Object t : tokens) {
                if (t instanceof Operator) {
                    Operator op = (Operator) t;
                    String name = op.getName();
                if ("Tr".equals(name)) {
                    if (!operands.isEmpty()) {
                        COSBase a0 = operands.get(operands.size() - 1);
                        if (a0 instanceof org.apache.pdfbox.cos.COSNumber) {
                            tr = ((org.apache.pdfbox.cos.COSNumber) a0).intValue();
                        }
                    }
                    operands.clear();
                    continue;
                }

                if ("Tj".equals(name) || "TJ".equals(name) || "'".equals(name) || "\"".equals(name)) {
                    out.totalShows++;
                    if (tr == 3) {
                        out.invisibleShows++;
                    }
                }
                    operands.clear();
                } else if (t instanceof COSBase) {
                    operands.add((COSBase) t);
                } else {
                    // ignore
                }
            }
        }
        return out;
    }

    private static final class TextShowStats {
        int totalShows;
        int invisibleShows;
    }

    private static final class DigitalBornResult {
        final boolean digitalBorn;
        final int extractedTextLen;
        final double invisibleTextShowRatio;
        DigitalBornResult(boolean digitalBorn, int extractedTextLen, double invisibleTextShowRatio) {
            this.digitalBorn = digitalBorn;
            this.extractedTextLen = extractedTextLen;
            this.invisibleTextShowRatio = invisibleTextShowRatio;
        }
    }

    private static String csvEscape(String s) {
        if (s == null) return "";
        String v = s;
        boolean needsQuotes = v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r");
        v = v.replace("\"", "\"\"");
        return needsQuotes ? ("\"" + v + "\"") : v;
    }
    public static List<File> LoadJsonFiles(String jsonPath){
        List<File> allFiles = new ArrayList<File>();
        Path jsonLocationPath = Paths.get(jsonPath).toAbsolutePath().normalize();

        try {
            List<Path> filePaths = Files.walk(jsonLocationPath, 1)
                    .filter(file -> !Files.isDirectory(file))
                    .filter(path -> !path.equals(jsonLocationPath))
                    .filter(f -> validJsonFile(f.getFileName().toString()))
                    .map(jsonLocationPath::relativize).collect(Collectors.toList());;
            // go through each path and get File
            for (Path filePath : filePaths) {
                File file = new File(jsonLocationPath+ "/" + filePath.toString());
                allFiles.add(file);
            }
        } catch (IOException e) {
            throw new RuntimeException("Could not load files!");
        }
        return allFiles;
    }

    public static boolean validJsonFile(String fileName){
        if (fileName.contains("..")) {
            return false;
        }
        if (!fileName.toLowerCase().endsWith("json")){
            return false;
        }
        return true;

    }
    public List<File> loadProjectFiles(String projectPath){
        List<File> allFiles = new ArrayList<File>();
//        String projectLocation = this.baseDir+"/"+projectName;
        Path projectLocationPath = Paths.get(projectPath).toAbsolutePath().normalize();

        try {
            List<Path> filePaths = Files.walk(projectLocationPath, 1)
                    .filter(file -> !Files.isDirectory(file))
                    .filter(path -> !path.equals(projectLocationPath))
                    .filter(f -> validOCRFile(f.getFileName().toString()))
                    .map(projectLocationPath::relativize).collect(Collectors.toList());
            // go through each path and get File
            for (Path filePath : filePaths) {
                File file = new File(projectLocationPath+ "/" + filePath.toString());
                allFiles.add(file);
            }
        } catch (IOException e) {
            throw new RuntimeException("Could not load files!");
        }
        return allFiles;
    }

    public static boolean validOCRFile(String fileName){
        if (fileName.contains("..")) {
            return false;
        }
        if (!fileName.toLowerCase().endsWith("pdf")
                && !fileName.toLowerCase().endsWith("png")
                && !fileName.toLowerCase().endsWith("tif")
                && !fileName.toLowerCase().endsWith("jpg")
                && !fileName.toLowerCase().endsWith("bmp")
                && !fileName.toLowerCase().endsWith("jpeg")
                && !fileName.toLowerCase().endsWith("tiff")){
            return false;
        }
        return true;

    }
//
//    public String getFileName(MultipartFile file) {
//        // Normalize file name
//        String fileName = StringUtils.cleanPath(file.getOriginalFilename());
//
//        if (validFile(fileName)){
//            return fileName;
//        }else{
//            throw new FileStorageException("Sorry! Filename contains invalid path sequence or not supported" + fileName);
//        }
//    }

//    public static List<File> LoadProjectFiles(String projectPath){
//        List<File> allFiles = new ArrayList<File>();
//        Path projectLocationPath = Paths.get(projectPath).toAbsolutePath().normalize();
//
//        try {
//            List<Path> filePaths = Files.walk(projectLocationPath, 1)
//                    .filter(file -> !Files.isDirectory(file))
//                    .filter(path -> !path.equals(projectLocationPath))
//                    .filter(f -> validFile(f.getFileName().toString()))
//                    .map(projectLocationPath::relativize).collect(Collectors.toList());;
//            // go through each path and get File
//            for (Path filePath : filePaths) {
//                File file = new File(projectLocationPath+ "/" + filePath.toString());
//                allFiles.add(file);
//            }
//        } catch (IOException e) {
//            throw new RuntimeException("Could not load files!");
//        }
//        return allFiles;
//    }
}
