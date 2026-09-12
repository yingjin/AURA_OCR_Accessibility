package edu.rice.mea.icr.controller;

import edu.rice.mea.icr.auth.IcrUserDetails;
import edu.rice.mea.icr.service.DocLayoutService;
import edu.rice.mea.icr.service.DocService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

@RestController
@CrossOrigin(origins = "http://localhost:5173", allowCredentials = "true")
// @CrossOrigin(origins = "http://localhost:4200", allowCredentials = "true")
public class DocController {
    private static final Logger logger = LoggerFactory.getLogger(DocController.class);

    @Autowired
    private DocService docService;

    @Autowired
    private DocLayoutService docLayoutService;

    /**
     * Handles the file upload from the frontend.
     *
     * @param file The PDF or TIF file uploaded by the user.
     * @return A ResponseEntity containing the OCR result and a unique file ID.
     */
    @PostMapping("/upload")
    @PreAuthorize("hasAuthority('SERVICE_upload')")
    public ResponseEntity<?> uploadAndProcessFile(
            @RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal IcrUserDetails user) {
        // 1. Basic validation to ensure a file was actually uploaded.
        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Please select a file to upload."));
        }

        try {
            // 2. Generate a unique identifier for this processing job/file.
            // This ID will be used later for downloading the searchable PDF.
            String fileId = UUID.randomUUID().toString();

            // 3. Call your core OCR processing function.
            Integer userId = user != null ? user.getUserId() : null;
            String ocrTextResult = docService.getOCRFromUpload(file, userId);

            // 4. Create a response object that matches what the React frontend expects.
            // The map will be automatically converted to JSON by Spring Boot.
            // e.g., { "text": "The extracted text...", "fileId": "unique-uuid-string" }
            Map<String, String> response = Map.of(
                    "text", ocrTextResult,
                    "fileId", fileId
            );

            // 5. Return the response with an HTTP 200 OK status.
            return ResponseEntity.ok(response);

        } catch (IOException e) {
            // Handle exceptions that might occur during file processing
            e.printStackTrace(); // Log the exception for debugging
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "An error occurred while processing the file: " + e.getMessage()));
        }
    }

   // @CrossOrigin(origins = "http://localhost:4200")
    @GetMapping("/getOCR")
    @PreAuthorize("hasAuthority('SERVICE_getOCR')")
    public String getOCR(
            @RequestParam("project") String projectName,
            @AuthenticationPrincipal IcrUserDetails user)
            throws IOException {
        Integer userId = user != null ? user.getUserId() : null;
        String returnMessage = docService.getOCR(projectName, userId);
        System.out.println(returnMessage);
        return returnMessage;
    }

    //@CrossOrigin(origins = "http://localhost:4200")
    @GetMapping("/loadToDB")
    @PreAuthorize("hasAuthority('SERVICE_loadToDB')")
    public String loadToDB(
            @RequestParam("project") String projectName,
            @AuthenticationPrincipal IcrUserDetails user)
            throws IOException, SQLException {
        Integer userId = user != null ? user.getUserId() : null;
        String returnMessage = docService.loadToDB(projectName, userId);
        return returnMessage;
    }

    @GetMapping("/getSearchablePDF")
    @PreAuthorize("hasAuthority('SERVICE_getSearchablePDF')")
    public ResponseEntity<?> getSearchablePDF(
            @RequestParam("project") String projectName,
            @AuthenticationPrincipal IcrUserDetails user) {
        try {
            Integer userId = user != null ? user.getUserId() : null;
            String returnMessage = docService.getSearchablePDFFromLayoutJson(projectName, userId);
            return ResponseEntity.ok(returnMessage);
        } catch (Exception e) {
            logger.error("getSearchablePDF failed for project={}", projectName, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/getAzureSearchablePDF")
    @PreAuthorize("hasAuthority('SERVICE_getAzureSearchablePDF')")
    public ResponseEntity<?> getAzureSearchablePDF(
            @RequestParam("project") String projectName,
            @AuthenticationPrincipal IcrUserDetails user) {
        try {
            Integer userId = user != null ? user.getUserId() : null;
            String returnMessage = docService.getSearchablePDF(projectName, userId);
            return ResponseEntity.ok(returnMessage);
        } catch (Exception e) {
            logger.error("getAzureSearchablePDF failed for project={}", projectName, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/getLayoutJson")
    @PreAuthorize("hasAuthority('SERVICE_getLayoutJson')")
    public ResponseEntity<?> getLayoutJson(
            @RequestParam("project") String projectName,
            @RequestParam(value = "enableFormulas", required = false, defaultValue = "false") boolean enableFormulas,
            @AuthenticationPrincipal IcrUserDetails user) {
        try {
            Integer userId = user != null ? user.getUserId() : null;
            String returnMessage = docLayoutService.getLayoutJson(projectName, userId, enableFormulas);
            return ResponseEntity.ok(returnMessage);
        } catch (Exception e) {
            logger.error("getLayoutJson failed for project={}", projectName, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Handles multiple file uploads and generates searchable PDFs.
     * Returns a list of downloadable files with session ID.
     */
    @PostMapping("/uploadSearchablePDF")
    @PreAuthorize("hasAnyAuthority('SERVICE_getSearchablePDF', 'SERVICE_uploadSearchablePDF')")
    public ResponseEntity<?> uploadSearchablePDF(
            @RequestParam("files") MultipartFile[] files,
            @AuthenticationPrincipal IcrUserDetails user) {
        if (files == null || files.length == 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "Please select at least one file to upload."));
        }

        try {
            Integer userId = user != null ? user.getUserId() : null;
            Map<String, Object> result = docService.getSearchablePDFFromUpload(files, userId);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            logger.error("uploadSearchablePDF failed", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "An error occurred while processing files: " + e.getMessage()));
        }
    }

    /**
     * Handles multiple file uploads and generates layout JSON for each.
     * @deprecated Use async job submit with serviceName=getLayoutJson and files instead.
     */
    @PostMapping("/uploadLayoutJson")
    @PreAuthorize("hasAuthority('SERVICE_getLayoutJson')")
    public ResponseEntity<?> uploadLayoutJson(
            @RequestParam("files") MultipartFile[] files,
            @RequestParam(value = "enableFormulas", required = false, defaultValue = "false") boolean enableFormulas,
            @AuthenticationPrincipal IcrUserDetails user) {
        if (files == null || files.length == 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "Please select at least one file to upload."));
        }
        try {
            Integer userId = user != null ? user.getUserId() : null;
            Map<String, Object> result = docLayoutService.getLayoutJsonFromUpload(files, userId, enableFormulas);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            logger.error("uploadLayoutJson failed", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "An error occurred while processing files: " + e.getMessage()));
        }
    }

    /**
     * Lists user's downloadable outputs, organized by service and project.
     */
    @GetMapping("/api/downloads")
    public ResponseEntity<?> listDownloads(@AuthenticationPrincipal IcrUserDetails user) {
        Integer userId = user != null ? user.getUserId() : null;
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(docService.listUserDownloads(userId));
    }

    /**
     * Downloads a file from user's layoutJson dir (getLayoutJson upload mode).
     * Also used by Layout Visualization after tagging-only / pipeline runs.
     */
    @GetMapping("/download/layoutJson/{fileName:.+}")
    @PreAuthorize("hasAnyAuthority("
            + "'SERVICE_getLayoutJson',"
            + "'SERVICE_mathpixJsonService',"
            + "'SERVICE_taggingPdf',"
            + "'SERVICE_getSearchablePDF',"
            + "'SERVICE_runPipeline',"
            + "'SERVICE_enhanceLayoutJsonWithMathpixIfPossible',"
            + "'SERVICE_generateAccessibilityReport'"
            + ")")
    public ResponseEntity<Resource> downloadLayoutJsonFile(
            @PathVariable String fileName,
            @AuthenticationPrincipal IcrUserDetails user) {
        try {
            Integer userId = user != null ? user.getUserId() : null;
            if (userId == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
            File file = docService.getDownloadFile(userId, fileName, null, "layoutJson");
            if (file == null || !file.exists()) {
                return ResponseEntity.notFound().build();
            }
            InputStream inputStream = new FileInputStream(file);
            Resource resource = new InputStreamResource(inputStream);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.getName() + "\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .contentLength(file.length())
                    .body(resource);
        } catch (Exception e) {
            logger.error("downloadLayoutJsonFile failed for fileName={}", fileName, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * Downloads digital-born CSV report from user's folder (detectDigitalBorn upload mode).
     */
    @GetMapping("/download/digitalBornReports/{fileName:.+}")
    @PreAuthorize("hasAnyAuthority('SERVICE_detectDigitalBorn', 'SERVICE_runPipeline')")
    public ResponseEntity<Resource> downloadDigitalBornReportFile(
            @PathVariable String fileName,
            @AuthenticationPrincipal IcrUserDetails user) {
        try {
            Integer userId = user != null ? user.getUserId() : null;
            if (userId == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
            File file = docService.getDownloadFile(userId, fileName, null, DocService.DIGITAL_BORN_REPORTS_SUBDIR);
            if (file == null || !file.exists()) {
                return ResponseEntity.notFound().build();
            }
            InputStream inputStream = new FileInputStream(file);
            Resource resource = new InputStreamResource(inputStream);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.getName() + "\"")
                    .contentType(MediaType.parseMediaType("text/csv"))
                    .contentLength(file.length())
                    .body(resource);
        } catch (Exception e) {
            logger.error("downloadDigitalBornReportFile failed for fileName={}", fileName, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * Downloads a page-text zip from user's pageText dir (exportPageText upload mode).
     */
    @GetMapping("/download/pageText/{fileName:.+}")
    @PreAuthorize("hasAuthority('SERVICE_exportPageText')")
    public ResponseEntity<Resource> downloadPageTextFile(
            @PathVariable String fileName,
            @AuthenticationPrincipal IcrUserDetails user) {
        try {
            Integer userId = user != null ? user.getUserId() : null;
            if (userId == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
            File file = docService.getDownloadFile(userId, fileName, null, "pageText");
            if (file == null || !file.exists()) {
                return ResponseEntity.notFound().build();
            }
            InputStream inputStream = new FileInputStream(file);
            Resource resource = new InputStreamResource(inputStream);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.getName() + "\"")
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .contentLength(file.length())
                    .body(resource);
        } catch (Exception e) {
            logger.error("downloadPageTextFile failed for fileName={}", fileName, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * Downloads a file from user's accessibilityReports dir (generateAccessibilityReport upload mode).
     */
    @GetMapping("/download/accessibilityReports/{fileName:.+}")
    @PreAuthorize("hasAnyAuthority('SERVICE_generateAccessibilityReport', 'SERVICE_taggingPdf')")
    public ResponseEntity<Resource> downloadAccessibilityReportFile(
            @PathVariable String fileName,
            @AuthenticationPrincipal IcrUserDetails user) {
        try {
            Integer userId = user != null ? user.getUserId() : null;
            if (userId == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
            File file = docService.getDownloadFile(userId, fileName, null, "accessibilityReports");
            if (file == null || !file.exists()) {
                return ResponseEntity.notFound().build();
            }
            InputStream inputStream = new FileInputStream(file);
            Resource resource = new InputStreamResource(inputStream);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.getName() + "\"")
                    .contentType(MediaType.TEXT_HTML)
                    .contentLength(file.length())
                    .body(resource);
        } catch (Exception e) {
            logger.error("downloadAccessibilityReportFile failed for fileName={}", fileName, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * Downloads an original uploaded file from the user's base directory (no subdir).
     * Useful for comparing Mathpix JSON / Azure layout against the source PDF.
     * Layout Visualization also uses this after tagging-only runs (no OCRed intermediate).
     */
    @GetMapping("/download/original/{fileName:.+}")
    @PreAuthorize("hasAnyAuthority("
            + "'SERVICE_mathpixJsonService',"
            + "'SERVICE_getLayoutJson',"
            + "'SERVICE_taggingPdf',"
            + "'SERVICE_getSearchablePDF',"
            + "'SERVICE_runPipeline',"
            + "'SERVICE_enhanceLayoutJsonWithMathpixIfPossible',"
            + "'SERVICE_generateAccessibilityReport'"
            + ")")
    public ResponseEntity<Resource> downloadOriginalFile(
            @PathVariable String fileName,
            @RequestParam(value = "project", required = false) String projectName,
            @AuthenticationPrincipal IcrUserDetails user) {
        try {
            Integer userId = user != null ? user.getUserId() : null;
            if (userId == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
            File file = docService.getOriginalFileForLayout(userId, fileName, projectName);
            if (file == null || !file.exists()) {
                return ResponseEntity.notFound().build();
            }
            InputStream inputStream = new FileInputStream(file);
            Resource resource = new InputStreamResource(inputStream);
            MediaType mediaType = fileName.toLowerCase().endsWith(".pdf") ? MediaType.APPLICATION_PDF : MediaType.APPLICATION_OCTET_STREAM;
            // Use inline so browsers can render the PDF inside an iframe instead of forcing download
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + file.getName() + "\"")
                    .contentType(mediaType)
                    .contentLength(file.length())
                    .body(resource);
        } catch (Exception e) {
            logger.error("downloadOriginalFile failed for fileName={}", fileName, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * Downloads a file from user's searchablePDF dir (getSearchablePDF upload mode).
     */
    @GetMapping("/download/{fileName}")
    @PreAuthorize("hasAnyAuthority('SERVICE_getSearchablePDF', 'SERVICE_uploadSearchablePDF')")
    public ResponseEntity<Resource> downloadFile(
            @PathVariable String fileName,
            @AuthenticationPrincipal IcrUserDetails user) {
        try {
            Integer userId = user != null ? user.getUserId() : null;
            if (userId == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
            
            File file = docService.getDownloadFile(userId, fileName);
            if (file == null || !file.exists()) {
                return ResponseEntity.notFound().build();
            }

            InputStream inputStream = new FileInputStream(file);
            Resource resource = new InputStreamResource(inputStream);
            
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                    .contentType(MediaType.APPLICATION_PDF)
                    .contentLength(file.length())
                    .body(resource);
        } catch (Exception e) {
            logger.error("downloadFile failed for fileName={}", fileName, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * Downloads a file from user's project subdir (searchablePDF, json, layoutJson).
     */
    @GetMapping("/download/project/{projectName}/{subdir}/{fileName:.+}")
    public ResponseEntity<Resource> downloadProjectFile(
            @PathVariable String projectName,
            @PathVariable String subdir,
            @PathVariable String fileName,
            @AuthenticationPrincipal IcrUserDetails user) {
        try {
            Integer userId = user != null ? user.getUserId() : null;
            if (userId == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
            
            File file = docService.getDownloadFile(userId, fileName, projectName, subdir);
            if (file == null || !file.exists()) {
                return ResponseEntity.notFound().build();
            }

            InputStream inputStream = new FileInputStream(file);
            Resource resource = new InputStreamResource(inputStream);
            String lower = fileName.toLowerCase();
            MediaType mediaType = lower.endsWith(".json") ? MediaType.APPLICATION_JSON
                    : lower.endsWith(".html") ? MediaType.TEXT_HTML
                    : lower.endsWith(".csv") ? MediaType.parseMediaType("text/csv")
                    : MediaType.APPLICATION_PDF;
            
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                    .contentType(mediaType)
                    .contentLength(file.length())
                    .body(resource);
        } catch (Exception e) {
            logger.error("downloadProjectFile failed", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * Downloads multiple files as a zip file.
     * Body: { "files": [ { "fileName": "...", "projectName": "..." (optional), "subdir": "..." (optional) }, ... ] }
     */
    @PostMapping("/api/downloads/batch")
    public ResponseEntity<Resource> batchDownloadFiles(
            @RequestBody Map<String, Object> body,
            @AuthenticationPrincipal IcrUserDetails user) {
        Integer userId = user != null ? user.getUserId() : null;
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> files = (List<Map<String, Object>>) body.get("files");
        if (files == null || files.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }

        try {
            File zipFile = docService.createZipFile(userId, files);
            if (zipFile == null || !zipFile.exists()) {
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
            }

            InputStream inputStream = new FileInputStream(zipFile);
            Resource resource = new InputStreamResource(inputStream);

            String zipFileName = "downloads.zip";
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + zipFileName + "\"")
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .contentLength(zipFile.length())
                    .body(resource);
        } catch (Exception e) {
            logger.error("batchDownloadFiles failed", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * Deletes files from user's directory.
     * Body: { "files": [ { "fileName": "...", "projectName": "..." (optional), "subdir": "..." (optional) }, ... ] }
     */
    @DeleteMapping("/api/downloads")
    public ResponseEntity<?> deleteFiles(
            @RequestBody Map<String, Object> body,
            @AuthenticationPrincipal IcrUserDetails user) {
        Integer userId = user != null ? user.getUserId() : null;
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> files = (List<Map<String, Object>>) body.get("files");
        if (files == null || files.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "No files specified"));
        }

        int deleted = 0;
        int failed = 0;
        for (Map<String, Object> fileInfo : files) {
            String fileName = (String) fileInfo.get("fileName");
            String projectName = (String) fileInfo.get("projectName");
            String subdir = (String) fileInfo.get("subdir");
            
            if (fileName == null || fileName.isBlank()) continue;
            
            if (docService.deleteFile(userId, fileName, projectName, subdir)) {
                deleted++;
            } else {
                failed++;
            }
        }

        return ResponseEntity.ok(Map.of(
                "deleted", deleted,
                "failed", failed,
                "message", "Deleted " + deleted + " file(s)" + (failed > 0 ? ", " + failed + " failed" : "")
        ));
    }
}
