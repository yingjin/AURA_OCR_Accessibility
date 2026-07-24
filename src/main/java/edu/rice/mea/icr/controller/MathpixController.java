package edu.rice.mea.icr.controller;

import edu.rice.mea.icr.auth.IcrUserDetails;
import edu.rice.mea.icr.service.DocIntelligenceProperties;
import edu.rice.mea.icr.service.MathpixService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/mathpix")
@CrossOrigin(origins = "http://localhost:5173")
public class MathpixController {

    private static final Logger logger = LoggerFactory.getLogger(MathpixController.class);

    @Autowired
    private MathpixService mathpixService;

    @Autowired
    private DocIntelligenceProperties docIntelligenceProperties;

    /**
     * Upload a PDF and run Mathpix on specific pages.
     *
     * @param file          PDF file to process
     * @param pages         optional comma-separated page specs: "1", "2-4", "1,3-5".
     *                      If null or blank, all pages are processed.
     * @param user          authenticated user (to resolve user layoutJson dir)
     * @return JSON list of generated *.mathpix.json file paths
     */
    @PostMapping("/pdf")
    @PreAuthorize("hasAuthority('SERVICE_mathpixJsonService')")
    public ResponseEntity<?> mathpixPdf(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "pages", required = false) String pages,
            @AuthenticationPrincipal IcrUserDetails user) {
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Please select a PDF file to upload."));
        }

        Integer userId = user != null ? user.getUserId() : null;
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        try {
            // Resolve user base directory: baseDIR/username
            String baseDir = docIntelligenceProperties.getBaseDIR();
            if (baseDir == null || baseDir.isBlank()) {
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(Map.of("error", "doci.baseDIR is not configured"));
            }
            String username = user.getUsername();
            Path userDir = edu.rice.mea.icr.auth.UsernameRules.resolveUserDir(baseDir, username);
            Files.createDirectories(userDir);

            // Save uploaded file directly under username folder
            Path pdfPath = userDir.resolve(file.getOriginalFilename());
            file.transferTo(pdfPath.toFile());

            // Layout JSON dir under user's base dir (no project)
            Path layoutJsonDir = userDir.resolve("layoutJson");

            List<String> pageSpecs;
            if (pages == null || pages.trim().isEmpty()) {
                pageSpecs = List.of(); // signal "all pages" to MathpixService
            } else {
                pageSpecs = Arrays.stream(pages.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .collect(Collectors.toList());
            }

            List<File> resultFiles = mathpixService.processPdfPages(pdfPath.toFile(), pageSpecs, layoutJsonDir);

            List<String> resultPaths = resultFiles.stream()
                    .map(File::getName)
                    .collect(Collectors.toList());

            return ResponseEntity.ok(Map.of(
                    "files", resultPaths,
                    "layoutJsonDir", layoutJsonDir.toAbsolutePath().toString(),
                    "mathpixDocsDir", MathpixService.resolveMathpixDocsDir(layoutJsonDir).toAbsolutePath().toString()
            ));
        } catch (Exception e) {
            logger.error("Mathpix PDF processing failed", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "An error occurred while processing the PDF with Mathpix: " + e.getMessage()));
        }
    }
}

