package edu.rice.mea.icr.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages async jobs. Submit returns immediately; processing runs in background
 * on a thread pool independent of the HTTP session. Job status is in memory
 * (lost on server restart); outputs are written to the user's directory on disk.
 */
@Service
public class JobService {

    private static final Logger logger = LoggerFactory.getLogger(JobService.class);

    public enum JobStatus { PENDING, RUNNING, COMPLETED, FAILED }

    public static class Job {
        public final String jobId;
        public final int userId;
        public final String serviceName;
        public String projectName;  // null for upload/uploadSearchablePDF/uploadLayoutJson
        public volatile JobStatus status = JobStatus.PENDING;
        public volatile String errorMessage;
        public volatile List<Map<String, String>> outputFiles = new ArrayList<>();
        public final Instant createdAt = Instant.now();
        public volatile Instant completedAt;

        public boolean forceRefresh;
        public List<String> pipelineServices;
        public boolean ocrDigitalBorn;
        /** When true, Azure prebuilt-layout is called with DocumentAnalysisFeature.FORMULAS. */
        public boolean enableFormulas;
        /** When true, generate figure alt text before PDF/UA tagging. */
        public boolean enableAltText;
        /** openai | gemini | claude */
        public String altTextProvider;
        /** Optional model override for the selected provider. */
        public String altTextModel;
        /** {@code withAltText} or {@code textOnly} for exportPageText service. */
        public String pageTextFigureMode;
        /** When true (exportPageText only), also write Tagged-&lt;base&gt;.pdf from the same layout JSON. */
        public boolean enableAccessiblePdf;

        public Job(String jobId, int userId, String serviceName, String projectName) {
            this.jobId = jobId;
            this.userId = userId;
            this.serviceName = serviceName;
            this.projectName = (projectName != null && !projectName.isBlank()) ? projectName.trim() : null;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("jobId", jobId);
            m.put("serviceName", serviceName);
            m.put("projectName", projectName);
            m.put("status", status.name().toLowerCase());
            if (errorMessage != null) m.put("error", errorMessage);
            if (outputFiles != null && !outputFiles.isEmpty()) m.put("files", outputFiles);
            m.put("createdAt", createdAt.toString());
            if (completedAt != null) m.put("completedAt", completedAt.toString());
            return m;
        }
    }

    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    private final JobFileStaging jobFileStaging;
    private final AsyncJobExecutor asyncJobExecutor;

    @Autowired
    public JobService(JobFileStaging jobFileStaging, AsyncJobExecutor asyncJobExecutor) {
        this.jobFileStaging = jobFileStaging;
        this.asyncJobExecutor = asyncJobExecutor;
    }

    public Job getJob(String jobId) {
        return jobs.get(jobId);
    }

    public List<Job> listJobsForUser(int userId) {
        return jobs.values().stream()
                .filter(j -> j.userId == userId)
                .sorted((a, b) -> b.createdAt.compareTo(a.createdAt))
                .collect(Collectors.toList());
    }

    /**
     * List all jobs (for admin). Jobs are stored in memory; order is reverse chronological (newest first).
     */
    public List<Job> listAllJobs() {
        return new ArrayList<>(jobs.values()).stream()
                .sorted((a, b) -> b.createdAt.compareTo(a.createdAt))
                .collect(Collectors.toList());
    }

    public Job createAndRun(int userId, String serviceName, String projectName, MultipartFile file, MultipartFile[] files, boolean forceRefresh) {
        return createAndRun(userId, serviceName, projectName, file, files, forceRefresh, null, false, false, false, null, null);
    }

    public Job createAndRun(int userId, String serviceName, String projectName, MultipartFile file, MultipartFile[] files,
                            boolean forceRefresh, List<String> pipelineServices, boolean ocrDigitalBorn) {
        return createAndRun(userId, serviceName, projectName, file, files, forceRefresh, pipelineServices, ocrDigitalBorn, false, false, null, null);
    }

    public Job createAndRun(int userId, String serviceName, String projectName, MultipartFile file, MultipartFile[] files,
                            boolean forceRefresh, List<String> pipelineServices, boolean ocrDigitalBorn, boolean enableFormulas) {
        return createAndRun(userId, serviceName, projectName, file, files, forceRefresh, pipelineServices, ocrDigitalBorn, enableFormulas, false, null, null);
    }

    public Job createAndRun(int userId, String serviceName, String projectName, MultipartFile file, MultipartFile[] files,
                            boolean forceRefresh, List<String> pipelineServices, boolean ocrDigitalBorn, boolean enableFormulas,
                            boolean enableAltText, String altTextProvider, String altTextModel) {
        return createAndRun(userId, serviceName, projectName, file, files, forceRefresh, pipelineServices,
                ocrDigitalBorn, enableFormulas, enableAltText, altTextProvider, altTextModel, null);
    }

    public Job createAndRun(int userId, String serviceName, String projectName, MultipartFile file, MultipartFile[] files,
                            boolean forceRefresh, List<String> pipelineServices, boolean ocrDigitalBorn, boolean enableFormulas,
                            boolean enableAltText, String altTextProvider, String altTextModel,
                            String pageTextFigureMode) {
        return createAndRun(userId, serviceName, projectName, file, files, forceRefresh, pipelineServices,
                ocrDigitalBorn, enableFormulas, enableAltText, altTextProvider, altTextModel, pageTextFigureMode, false);
    }

    public Job createAndRun(int userId, String serviceName, String projectName, MultipartFile file, MultipartFile[] files,
                            boolean forceRefresh, List<String> pipelineServices, boolean ocrDigitalBorn, boolean enableFormulas,
                            boolean enableAltText, String altTextProvider, String altTextModel,
                            String pageTextFigureMode, boolean enableAccessiblePdf) {
        String jobId = UUID.randomUUID().toString();
        String proj = projectName != null && !projectName.isBlank() ? projectName.trim() : null;
        Job job = new Job(jobId, userId, serviceName, proj);
        job.forceRefresh = forceRefresh;
        job.pipelineServices = pipelineServices;
        job.ocrDigitalBorn = ocrDigitalBorn;
        job.enableFormulas = enableFormulas;
        job.enableAltText = enableAltText;
        job.altTextProvider = altTextProvider != null && !altTextProvider.isBlank() ? altTextProvider.trim() : null;
        job.altTextModel = altTextModel != null && !altTextModel.isBlank() ? altTextModel.trim() : null;
        job.pageTextFigureMode = pageTextFigureMode != null && !pageTextFigureMode.isBlank() ? pageTextFigureMode.trim() : null;
        job.enableAccessiblePdf = enableAccessiblePdf;
        jobs.put(jobId, job);

        JobPayload payload;
        try {
            payload = jobFileStaging.stage(userId, jobId, file, files);
        } catch (IOException e) {
            logger.error("Failed to stage uploads for job {}", jobId, e);
            job.status = JobStatus.FAILED;
            job.errorMessage = "Failed to save uploaded files: " + e.getMessage();
            job.completedAt = Instant.now();
            return job;
        }

        asyncJobExecutor.execute(job, payload);
        return job;
    }
}
