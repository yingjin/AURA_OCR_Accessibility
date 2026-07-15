package edu.rice.mea.icr.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Database operations for UsageLog table.
 */
public class UsageLogDB {
    
    /**
     * Insert a usage log entry and return the generated log_id.
     */
    public static int add(Connection conn, UsageLog log) throws SQLException {
        String sql = "INSERT INTO usage_log (user_id, filename, status, filesize, projectname, service_name) VALUES (?, ?, ?, ?, ?, ?)";
        
        try (PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            if (log.getUserId() != null) {
                pstmt.setInt(1, log.getUserId());
            } else {
                pstmt.setNull(1, java.sql.Types.INTEGER);
            }
            pstmt.setString(2, log.getFilename());
            pstmt.setString(3, log.getStatus());
            if (log.getFilesize() != null) {
                pstmt.setLong(4, log.getFilesize());
            } else {
                pstmt.setNull(4, java.sql.Types.BIGINT);
            }
            if (log.getProjectname() != null && !log.getProjectname().isEmpty()) {
                pstmt.setString(5, log.getProjectname());
            } else {
                pstmt.setNull(5, java.sql.Types.VARCHAR);
            }
            pstmt.setString(6, log.getServiceName());
            
            int insertedRow = pstmt.executeUpdate();
            if (insertedRow > 0) {
                try (ResultSet rs = pstmt.getGeneratedKeys()) {
                    if (rs.next()) {
                        return rs.getInt(1);
                    }
                }
            }
        } catch (SQLException e) {
            e.printStackTrace();
            throw e;
        }
        return -1;
    }

    /**
     * Query usage logs by date range. Returns logs grouped by user_id, service_name, projectname, and timestamp (rounded to minute).
     * startDate and endDate are inclusive. If null, no date filtering is applied.
     */
    public static List<UsageLog> queryByDateRange(Connection conn, LocalDate startDate, LocalDate endDate) throws SQLException {
        return queryByDateRange(conn, startDate, endDate, null);
    }

    /**
     * Query usage logs by date range, optionally restricted to a single user.
     * startDate and endDate are inclusive. If null, no date filtering is applied for that bound.
     */
    public static List<UsageLog> queryByDateRange(Connection conn, LocalDate startDate, LocalDate endDate, Integer userId) throws SQLException {
        List<UsageLog> logs = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
            "SELECT log_id, user_id, timestamp, filename, status, filesize, projectname, service_name " +
            "FROM usage_log WHERE 1=1"
        );
        
        if (userId != null) {
            sql.append(" AND user_id = ?");
        }
        if (startDate != null) {
            sql.append(" AND timestamp >= ?");
        }
        if (endDate != null) {
            sql.append(" AND timestamp < ?");
        }
        sql.append(" ORDER BY timestamp DESC");
        
        try (PreparedStatement pstmt = conn.prepareStatement(sql.toString())) {
            int paramIndex = 1;
            if (userId != null) {
                pstmt.setInt(paramIndex++, userId);
            }
            if (startDate != null) {
                pstmt.setTimestamp(paramIndex++, Timestamp.valueOf(startDate.atStartOfDay()));
            }
            if (endDate != null) {
                // endDate is exclusive, so use start of next day
                pstmt.setTimestamp(paramIndex++, Timestamp.valueOf(endDate.plusDays(1).atStartOfDay()));
            }
            
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    int logId = rs.getInt("log_id");
                    Integer uid = rs.getObject("user_id", Integer.class);
                    Timestamp ts = rs.getTimestamp("timestamp");
                    OffsetDateTime timestamp = ts != null ? OffsetDateTime.ofInstant(ts.toInstant(), java.time.ZoneId.systemDefault()) : null;
                    String filename = rs.getString("filename");
                    String status = rs.getString("status");
                    Long filesize = rs.getObject("filesize", Long.class);
                    String projectname = rs.getString("projectname");
                    String serviceName = rs.getString("service_name");
                    
                    logs.add(new UsageLog(logId, uid, timestamp, filename, status, filesize, projectname, serviceName));
                }
            }
        }
        return logs;
    }
}
