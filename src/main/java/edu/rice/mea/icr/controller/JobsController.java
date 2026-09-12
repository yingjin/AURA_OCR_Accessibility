package edu.rice.mea.icr.controller;

import edu.rice.mea.icr.auth.IcrUserDetails;
import edu.rice.mea.icr.auth.UserAuthRepository;
import edu.rice.mea.icr.service.JobService;
import edu.rice.mea.icr.service.UsageLogService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Handles async job submission and status for the authenticated user.
 */
@RestController
@RequestMapping("/api/jobs")
@CrossOrigin(origins = "http://localhost:5173")
public class JobsController {

    private final JobService jobService;
    private final UsageLogService usageLogService;
    private final UserAuthRepository userAuthRepository;

    public JobsController(JobService jobService, UsageLogService usageLogService, UserAuthRepository userAuthRepository) {
        this.jobService = jobService;
        this.usageLogService = usageLogService;
        this.userAuthRepository = userAuthRepository;
    }

    private static final List<String> PROJECT_SERVICES = List.of(
            "getOCR",
            "getAzureSearchablePDF",
            "loadToDB",
            "enhanceLayoutJsonWithMathpixIfPossible",
            "taggingPdf",
            "exportPageText",
            "generateAccessibilityReport"
    );
    private static final List<String> FILE_SERVICES = List.of(
            "upload",
            "enhanceLayoutJsonWithMathpixIfPossible",
            "taggingPdf",
            "exportPageText",
            "generateAccessibilityReport"
    );

    /**
     * Submit an async job. Returns immediately with jobId.
     */
    @PostMapping("/submit")
    public ResponseEntity<?> submit(
            @RequestParam("serviceName") String serviceName,
            @RequestParam(value = "projectName", required = false) String projectName,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "files", required = false) MultipartFile[] files,
            @RequestParam(value = "forceRefresh", required = false, defaultValue = "false") boolean forceRefresh,
            @RequestParam(value = "pipelineServices", required = false) String pipelineServices,
            @RequestParam(value = "ocrDigitalBorn", required = false, defaultValue = "false") boolean ocrDigitalBorn,
            @RequestParam(value = "enableFormulas", required = false, defaultValue = "false") boolean enableFormulas,
            @RequestParam(value = "enableAltText", required = false, defaultValue = "false") boolean enableAltText,
            @RequestParam(value = "altTextProvider", required = false) String altTextProvider,
            @RequestParam(value = "altTextModel", required = false) String altTextModel,
            @RequestParam(value = "pageTextFigureMode", required = false) String pageTextFigureMode,
            @RequestParam(value = "enableAccessiblePdf", required = false, defaultValue = "false") boolean enableAccessiblePdf,
            @AuthenticationPrincipal IcrUserDetails user) {

        Integer userId = user != null ? user.getUserId() : null;
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not authenticated"));
        }
        if ("uploadSearchablePDF".equals(serviceName)) {
            serviceName = "getSearchablePDF";
        }
        String requiredAuth = "SERVICE_" + serviceName;
        boolean hasAccess = switch (serviceName) {
            case "getSearchablePDF" -> user.getAuthorities().stream().anyMatch(a ->
                    "SERVICE_getSearchablePDF".equals(a.getAuthority())
                            || "SERVICE_uploadSearchablePDF".equals(a.getAuthority()));
            case "generateAccessibilityReport" -> user.getAuthorities().stream().anyMatch(a ->
                    "SERVICE_generateAccessibilityReport".equals(a.getAuthority())
                            || "SERVICE_taggingPdf".equals(a.getAuthority()));
            case "exportPageText" -> user.getAuthorities().stream().anyMatch(a ->
                    "SERVICE_exportPageText".equals(a.getAuthority())
                            || "SERVICE_taggingPdf".equals(a.getAuthority()));
            default -> user.getAuthorities().stream().anyMatch(a -> requiredAuth.equals(a.getAuthority()));
        };
        if (!hasAccess) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "No access to service: " + serviceName));
        }

        if (PROJECT_SERVICES.contains(serviceName) && !"enhanceLayoutJsonWithMathpixIfPossible".equals(serviceName)
                && !"taggingPdf".equals(serviceName)
                && !"exportPageText".equals(serviceName)
                && !"generateAccessibilityReport".equals(serviceName)
                && !"runPipeline".equals(serviceName)
                && (projectName == null || projectName.isBlank())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Project name required for service: " + serviceName));
        }
        if (serviceName.equals("upload") && (file == null || file.isEmpty())) {
            return ResponseEntity.badRequest().body(Map.of("error", "File required for upload"));
        }
        if (serviceName.equals("getLayoutJson")
                || serviceName.equals("enhanceLayoutJsonWithMathpixIfPossible")
                || serviceName.equals("taggingPdf")
                || serviceName.equals("exportPageText")
                || serviceName.equals("generateAccessibilityReport")
                || serviceName.equals("detectDigitalBorn")
                || serviceName.equals("getSearchablePDF")
                || serviceName.equals("runPipeline")) {
            boolean hasProject = projectName != null && !projectName.isBlank();
            boolean hasFiles = files != null && files.length > 0;
            if (!hasProject && !hasFiles) {
                return ResponseEntity.badRequest().body(Map.of("error", "Provide either projectName or files for service: " + serviceName));
            }
        }

        List<String> pipelineStepList = null;
        if ("runPipeline".equals(serviceName)) {
            if (pipelineServices == null || pipelineServices.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "Select at least one pipeline step"));
            }
            pipelineStepList = Arrays.stream(pipelineServices.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toList());
            if (pipelineStepList.isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("error", "Select at least one pipeline step"));
            }
        }

        MultipartFile[] safeFiles = files != null ? files : new MultipartFile[0];
        JobService.Job job = jobService.createAndRun(
                userId.intValue(), serviceName, projectName, file, safeFiles, forceRefresh, pipelineStepList,
                ocrDigitalBorn, enableFormulas, enableAltText, altTextProvider, altTextModel,
                pageTextFigureMode, enableAccessiblePdf);

        return ResponseEntity.ok(Map.of(
                "jobId", job.jobId,
                "message", "Job submitted. It will continue in the background even if you log out. Results will appear in Downloads when complete."
        ));
    }

    /**
     * List the current user's jobs. Without dates: in-memory session jobs.
     * With startDate/endDate: historical jobs from usage_log for this user only.
     */
    @GetMapping("/mine")
    public ResponseEntity<?> myJobs(
            @RequestParam(value = "startDate", required = false) String startDateStr,
            @RequestParam(value = "endDate", required = false) String endDateStr,
            @AuthenticationPrincipal IcrUserDetails user) {
        Integer userId = user != null ? user.getUserId() : null;
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        LocalDate startDate = null;
        LocalDate endDate = null;
        if (startDateStr != null && !startDateStr.isBlank()) {
            try {
                startDate = LocalDate.parse(startDateStr, DateTimeFormatter.ISO_DATE);
            } catch (Exception e) {
                return ResponseEntity.badRequest().body(Map.of("error", "Invalid startDate format. Use YYYY-MM-DD"));
            }
        }
        if (endDateStr != null && !endDateStr.isBlank()) {
            try {
                endDate = LocalDate.parse(endDateStr, DateTimeFormatter.ISO_DATE);
            } catch (Exception e) {
                return ResponseEntity.badRequest().body(Map.of("error", "Invalid endDate format. Use YYYY-MM-DD"));
            }
        }

        String username = userAuthRepository.findUsernameByUserId(userId);
        List<Map<String, Object>> result = new ArrayList<>();

        if (startDate != null || endDate != null) {
            for (Map<String, Object> job : usageLogService.getHistoricalJobs(startDate, endDate, userId)) {
                Map<String, Object> m = new LinkedHashMap<>(job);
                m.put("username", username);
                result.add(m);
            }
        } else {
            for (JobService.Job job : jobService.listJobsForUser(userId)) {
                Map<String, Object> m = new LinkedHashMap<>(job.toMap());
                m.put("userId", userId);
                m.put("username", username);
                m.put("isHistorical", false);
                result.add(m);
            }
        }
        return ResponseEntity.ok(result);
    }

    @GetMapping("/{jobId}")
    public ResponseEntity<?> status(@PathVariable String jobId, @AuthenticationPrincipal IcrUserDetails user) {
        Integer userId = user != null ? user.getUserId() : null;
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        JobService.Job job = jobService.getJob(jobId);
        if (job == null) {
            return ResponseEntity.notFound().build();
        }
        if (job.userId != userId) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        Map<String, Object> m = new LinkedHashMap<>(job.toMap());
        m.put("userId", userId);
        m.put("username", userAuthRepository.findUsernameByUserId(userId));
        m.put("isHistorical", false);
        m.put("outputFiles", job.outputFiles);
        return ResponseEntity.ok(m);
    }
}
