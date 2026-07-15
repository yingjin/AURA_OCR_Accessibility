package edu.rice.mea.icr.service;

import edu.rice.mea.icr.db.DBManager;
import edu.rice.mea.icr.db.UsageLog;
import edu.rice.mea.icr.db.UsageLogDB;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Service for logging usage of ICR services.
 */
@Service
public class UsageLogService {

    private final DocIntelligenceProperties props;

    public UsageLogService(DocIntelligenceProperties props) {
        this.props = props;
    }

    private Connection getConnection() throws SQLException {
        return DBManager.getConnection(props.getUrl(), props.getUsername(), props.getPassword());
    }

    /**
     * Log a usage event (file processing).
     * 
     * @param userId User ID (can be null)
     * @param filename Name of the file processed
     * @param status "completed" or "failed"
     * @param filesize File size in bytes (can be null)
     * @param projectname Project name if available (can be null)
     * @param serviceName Service name (getOCR, getAzureSearchablePDF, getLayoutJson, loadToDB, upload, uploadSearchablePDF)
     * @return log_id if successful, -1 if failed
     */
    public int logUsage(Integer userId, String filename, String status, Long filesize, String projectname, String serviceName) {
        if (filename == null || filename.isEmpty()) {
            return -1;
        }
        if (!"completed".equals(status) && !"failed".equals(status)) {
            return -1;
        }
        if (serviceName == null || serviceName.isEmpty()) {
            return -1;
        }
        
        try (Connection conn = getConnection()) {
            UsageLog log = new UsageLog(userId, filename, status, filesize, projectname, serviceName);
            return UsageLogDB.add(conn, log);
        } catch (SQLException e) {
            System.err.println("Failed to log usage: " + e.getMessage());
            e.printStackTrace();
            return -1;
        }
    }

    /**
     * Get historical jobs from UsageLog table, grouped by user/service/project/timestamp.
     * Returns a list of job-like maps compatible with JobService.Job format.
     * startDate and endDate are inclusive. If both null, returns empty list (use in-memory jobs instead).
     * When {@code userId} is non-null, only that user's logs are included.
     */
    public List<Map<String, Object>> getHistoricalJobs(LocalDate startDate, LocalDate endDate) {
        return getHistoricalJobs(startDate, endDate, null);
    }

    public List<Map<String, Object>> getHistoricalJobs(LocalDate startDate, LocalDate endDate, Integer userId) {
        List<Map<String, Object>> jobs = new ArrayList<>();
        if (startDate == null && endDate == null) {
            return jobs; // No date filter means use in-memory jobs
        }
        
        try (Connection conn = getConnection()) {
            List<UsageLog> logs = UsageLogDB.queryByDateRange(conn, startDate, endDate, userId);
            
            // Group logs by user_id, service_name, projectname, and timestamp (rounded to minute)
            // Each group becomes one "job" entry
            Map<String, Map<String, Object>> jobGroups = new LinkedHashMap<>();
            
            for (UsageLog log : logs) {
                // Create a key: userId_serviceName_projectName_timestampMinute
                String projectName = log.getProjectname() != null ? log.getProjectname() : "";
                OffsetDateTime ts = log.getTimestamp();
                String timestampKey = ts != null 
                    ? ts.toLocalDateTime().withSecond(0).withNano(0).toString() 
                    : "";
                String groupKey = log.getUserId() + "_" + log.getServiceName() + "_" + projectName + "_" + timestampKey;
                
                if (!jobGroups.containsKey(groupKey)) {
                    Map<String, Object> job = new LinkedHashMap<>();
                    job.put("jobId", "historical_" + log.getLogId()); // Synthetic ID
                    job.put("userId", log.getUserId());
                    job.put("serviceName", log.getServiceName());
                    job.put("projectName", log.getProjectname());
                    job.put("status", log.getStatus()); // "completed" or "failed"
                    job.put("createdAt", ts != null ? ts.toString() : null);
                    job.put("completedAt", ts != null ? ts.toString() : null);
                    job.put("files", new ArrayList<Map<String, Object>>());
                    job.put("isHistorical", true); // Flag to indicate this is from DB
                    jobGroups.put(groupKey, job);
                }
                
                // Add file info to the job's files list
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> files = (List<Map<String, Object>>) jobGroups.get(groupKey).get("files");
                Map<String, Object> fileInfo = new LinkedHashMap<>();
                fileInfo.put("filename", log.getFilename());
                fileInfo.put("status", log.getStatus());
                fileInfo.put("filesize", log.getFilesize());
                files.add(fileInfo);
            }
            
            jobs.addAll(jobGroups.values());
        } catch (SQLException e) {
            System.err.println("Failed to query historical jobs: " + e.getMessage());
            e.printStackTrace();
        }
        
        return jobs;
    }
}
