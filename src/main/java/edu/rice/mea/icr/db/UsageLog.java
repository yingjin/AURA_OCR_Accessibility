package edu.rice.mea.icr.db;

import java.time.OffsetDateTime;

/**
 * Usage log record from the UsageLog table.
 */
public class UsageLog {
    private final int logId;
    private final Integer userId;
    private final OffsetDateTime timestamp;
    private final String filename;
    private final String status;
    private final Long filesize;
    private final String projectname;
    private final String serviceName;

    public UsageLog(int logId, Integer userId, OffsetDateTime timestamp, String filename, 
                    String status, Long filesize, String projectname, String serviceName) {
        this.logId = logId;
        this.userId = userId;
        this.timestamp = timestamp;
        this.filename = filename;
        this.status = status;
        this.filesize = filesize;
        this.projectname = projectname;
        this.serviceName = serviceName;
    }

    // Constructor without logId (for inserts)
    public UsageLog(Integer userId, String filename, String status, Long filesize, String projectname, String serviceName) {
        this(-1, userId, null, filename, status, filesize, projectname, serviceName);
    }

    public int getLogId() {
        return logId;
    }

    public Integer getUserId() {
        return userId;
    }

    public OffsetDateTime getTimestamp() {
        return timestamp;
    }

    public String getFilename() {
        return filename;
    }

    public String getStatus() {
        return status;
    }

    public Long getFilesize() {
        return filesize;
    }

    public String getProjectname() {
        return projectname;
    }

    public String getServiceName() {
        return serviceName;
    }
}
