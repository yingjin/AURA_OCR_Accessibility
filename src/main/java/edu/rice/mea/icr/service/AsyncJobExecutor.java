package edu.rice.mea.icr.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/**
 * Runs submitted jobs on a background thread pool. Separate from {@link JobService}
 * so Spring's {@link Async} proxy is applied (self-invocation within JobService
 * would run synchronously on the HTTP thread).
 */
@Service
public class AsyncJobExecutor {

    private static final Logger logger = LoggerFactory.getLogger(AsyncJobExecutor.class);

    private final DocService docService;
    private final DocLayoutService docLayoutService;
    private final JobFileStaging jobFileStaging;

    @Autowired
    public AsyncJobExecutor(DocService docService, DocLayoutService docLayoutService, JobFileStaging jobFileStaging) {
        this.docService = docService;
        this.docLayoutService = docLayoutService;
        this.jobFileStaging = jobFileStaging;
    }

    @Async("jobExecutor")
    public void execute(JobService.Job job, JobPayload payload) {
        job.status = JobService.JobStatus.RUNNING;
        try {
            MultipartFile single = payload.singleFile;
            MultipartFile[] files = payload.nonEmptyFiles();
            switch (job.serviceName) {
                case "upload":
                    String text = docService.getOCRFromUpload(single, job.userId);
                    job.outputFiles = List.of(Map.of("type", "text", "content", text != null ? text : ""));
                    break;
                case "getSearchablePDF":
                    if (job.projectName != null && !job.projectName.isBlank()) {
                        String pdfMsg = docService.getSearchablePDFFromLayoutJson(
                                job.projectName, job.userId, job.forceRefresh, job.enableFormulas);
                        job.outputFiles = List.of(Map.of("type", "message", "content", pdfMsg != null ? pdfMsg : ""));
                    } else {
                        Map<String, Object> res = docService.getSearchablePDFFromUpload(
                                files, job.userId, job.forceRefresh, job.enableFormulas);
                        @SuppressWarnings("unchecked")
                        List<Map<String, String>> list = (List<Map<String, String>>) res.get("files");
                        if (list != null) job.outputFiles = list;
                    }
                    break;
                case "enhanceLayoutJsonWithMathpixIfPossible":
                    if (job.projectName != null && !job.projectName.isBlank()) {
                        Map<String, Object> enhanceProj = docLayoutService.enhanceLayoutJsonWithMathpixIfPossible(
                                job.projectName, job.userId, job.forceRefresh);
                        @SuppressWarnings("unchecked")
                        List<Map<String, String>> enhanceProjList = (List<Map<String, String>>) enhanceProj.get("files");
                        if (enhanceProjList != null) job.outputFiles = enhanceProjList;
                    } else {
                        Map<String, Object> enhanceUp = docLayoutService.enhanceLayoutJsonWithMathpixIfPossibleFromUpload(
                                files, job.userId, job.forceRefresh);
                        @SuppressWarnings("unchecked")
                        List<Map<String, String>> enhanceUpList = (List<Map<String, String>>) enhanceUp.get("files");
                        if (enhanceUpList != null) job.outputFiles = enhanceUpList;
                    }
                    break;
                case "taggingPdf":
                    if (job.projectName != null && !job.projectName.isBlank()) {
                        String tagMsg = docService.taggingPdfFromProject(
                                job.projectName, job.userId, job.forceRefresh, job.enableFormulas,
                                job.enableAltText, job.altTextProvider, job.altTextModel);
                        job.outputFiles = List.of(Map.of("type", "message", "content", tagMsg != null ? tagMsg : ""));
                    } else {
                        Map<String, Object> tagUp = docService.taggingPdfFromUpload(
                                files, job.userId, job.forceRefresh, job.enableFormulas,
                                job.enableAltText, job.altTextProvider, job.altTextModel);
                        @SuppressWarnings("unchecked")
                        List<Map<String, String>> tagList = (List<Map<String, String>>) tagUp.get("files");
                        if (tagList != null) job.outputFiles = tagList;
                    }
                    break;
                case "exportPageText":
                    if (job.projectName != null && !job.projectName.isBlank()) {
                        String pageTextMsg = docService.exportPageTextFromProject(
                                job.projectName, job.userId, job.forceRefresh, job.enableFormulas,
                                job.enableAltText, job.altTextProvider, job.altTextModel, job.pageTextFigureMode,
                                job.enableAccessiblePdf);
                        job.outputFiles = List.of(Map.of("type", "message", "content", pageTextMsg != null ? pageTextMsg : ""));
                    } else {
                        Map<String, Object> pageTextUp = docService.exportPageTextFromUpload(
                                files, job.userId, job.forceRefresh, job.enableFormulas,
                                job.enableAltText, job.altTextProvider, job.altTextModel, job.pageTextFigureMode,
                                job.enableAccessiblePdf);
                        @SuppressWarnings("unchecked")
                        List<Map<String, String>> pageTextList = (List<Map<String, String>>) pageTextUp.get("files");
                        if (pageTextList != null) job.outputFiles = pageTextList;
                    }
                    break;
                case "generateAccessibilityReport":
                    if (job.projectName != null && !job.projectName.isBlank()) {
                        String reportMsg = docService.generateAccessibilityReportFromProject(
                                job.projectName, job.userId, job.forceRefresh);
                        job.outputFiles = List.of(Map.of("type", "message", "content", reportMsg != null ? reportMsg : ""));
                    } else {
                        Map<String, Object> reportUp = docService.generateAccessibilityReportFromUpload(
                                files, job.userId, job.forceRefresh);
                        @SuppressWarnings("unchecked")
                        List<Map<String, String>> reportList = (List<Map<String, String>>) reportUp.get("files");
                        if (reportList != null) job.outputFiles = reportList;
                    }
                    break;
                case "getOCR":
                    String msg = docService.getOCR(job.projectName, job.userId);
                    job.outputFiles = List.of(Map.of("type", "message", "content", msg != null ? msg : ""));
                    break;
                case "getAzureSearchablePDF":
                    String azurePdfMsg = docService.getSearchablePDF(job.projectName, job.userId);
                    job.outputFiles = List.of(Map.of("type", "message", "content", azurePdfMsg != null ? azurePdfMsg : ""));
                    break;
                case "getLayoutJson":
                    if (job.projectName != null && !job.projectName.isBlank()) {
                        String layoutMsg = docLayoutService.getLayoutJson(
                                job.projectName, job.userId, job.enableFormulas);
                        job.outputFiles = List.of(Map.of("type", "message", "content", layoutMsg != null ? layoutMsg : ""));
                    } else {
                        Map<String, Object> layoutRes = docLayoutService.getLayoutJsonFromUpload(
                                files, job.userId, job.enableFormulas);
                        @SuppressWarnings("unchecked")
                        List<Map<String, String>> layoutList = (List<Map<String, String>>) layoutRes.get("files");
                        if (layoutList != null) job.outputFiles = layoutList;
                    }
                    break;
                case "loadToDB":
                    String dbMsg = docService.loadToDB(job.projectName, job.userId);
                    job.outputFiles = List.of(Map.of("type", "message", "content", dbMsg != null ? dbMsg : ""));
                    break;
                case "detectDigitalBorn":
                    if (job.projectName != null && !job.projectName.isBlank()) {
                        String bornMsg = docService.generateDigitalBornCsv(job.projectName, job.userId);
                        job.outputFiles = List.of(Map.of("type", "message", "content", bornMsg != null ? bornMsg : ""));
                    } else {
                        String bornUpMsg = docService.generateDigitalBornCsvFromUpload(files, job.userId);
                        job.outputFiles = List.of(Map.of("type", "message", "content", bornUpMsg != null ? bornUpMsg : ""));
                    }
                    break;
                case "runPipeline":
                    Map<String, Object> pipelineRes = docService.runPipeline(
                            job.pipelineServices, job.projectName, files,
                            job.ocrDigitalBorn, job.forceRefresh, job.enableFormulas,
                            job.enableAltText, job.altTextProvider, job.altTextModel, job.userId);
                    @SuppressWarnings("unchecked")
                    List<Map<String, String>> pipelineList = (List<Map<String, String>>) pipelineRes.get("files");
                    if (pipelineList != null) job.outputFiles = pipelineList;
                    break;
                default:
                    throw new IllegalArgumentException("Unknown service: " + job.serviceName);
            }
            job.status = JobService.JobStatus.COMPLETED;
        } catch (Throwable e) {
            logger.error("Job {} failed", job.jobId, e);
            job.status = JobService.JobStatus.FAILED;
            job.errorMessage = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        } finally {
            job.completedAt = java.time.Instant.now();
            jobFileStaging.cleanup(payload);
        }
    }
}
