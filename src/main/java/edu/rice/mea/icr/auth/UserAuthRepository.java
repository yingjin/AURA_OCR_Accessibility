package edu.rice.mea.icr.auth;

import edu.rice.mea.icr.db.User;
import edu.rice.mea.icr.service.DocIntelligenceProperties;
import org.springframework.stereotype.Repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Loads users and their service access from users and user_service_access tables.
 */
@Repository
public class UserAuthRepository {

    private final DocIntelligenceProperties props;

    public UserAuthRepository(DocIntelligenceProperties props) {
        this.props = props;
    }

    private Connection getConnection() throws SQLException {
        return edu.rice.mea.icr.db.DBManager.getConnection(props.getUrl(), props.getUsername(), props.getPassword());
    }

    /**
     * Find user by username. Returns null if not found or inactive.
     */
    public User findByUsername(String username) {
        String sql = "SELECT user_id, username, password_hash, active FROM users WHERE username = ? AND active = true";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new User(
                            rs.getInt("user_id"),
                            rs.getString("username"),
                            rs.getString("password_hash"),
                            rs.getBoolean("active")
                    );
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load user: " + e.getMessage(), e);
        }
        return null;
    }

    /**
     * Load service names (getOCR, getAzureSearchablePDF, etc.) for the given user_id.
     */
    public List<String> findServiceNamesByUserId(int userId) {
        String sql = "SELECT service_name FROM user_service_access WHERE user_id = ?";
        List<String> services = new ArrayList<>();
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    services.add(rs.getString("service_name"));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load user services: " + e.getMessage(), e);
        }
        return services;
    }

    /**
     * Load role names (e.g. admin) for the given user_id from UserRoles join Roles.
     */
    public List<String> findRoleNamesByUserId(int userId) {
        String sql = "SELECT r.role_name FROM user_roles ur JOIN roles r ON ur.role_id = r.role_id WHERE ur.user_id = ?";
        List<String> roles = new ArrayList<>();
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    roles.add(rs.getString("role_name"));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load user roles: " + e.getMessage(), e);
        }
        return roles;
    }

    /**
     * Returns true if a user with this username already exists (any active state).
     */
    public boolean existsByUsername(String username) {
        String sql = "SELECT 1 FROM users WHERE username = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to check username: " + e.getMessage(), e);
        }
    }

    /**
     * Get username from user_id. Returns null if user not found.
     */
    public String findUsernameByUserId(int userId) {
        String sql = "SELECT username FROM users WHERE user_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getString("username");
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load username: " + e.getMessage(), e);
        }
        return null;
    }

    /**
     * Create a new user and grant the given service names. Password must already be hashed (e.g. bcrypt).
     * Returns the new user_id.
     * @throws IllegalArgumentException if username is taken
     */
    public int createUser(String username, String passwordHash, boolean active, List<String> serviceNames) {
        String safeUsername = UsernameRules.requireValid(username);
        if (passwordHash == null || passwordHash.isBlank()) {
            throw new IllegalArgumentException("Password hash is required");
        }
        if (existsByUsername(safeUsername)) {
            throw new IllegalArgumentException("Username already exists: " + safeUsername);
        }
        List<String> validServices = Arrays.asList(
                "getOCR", "getSearchablePDF", "getAzureSearchablePDF", "getLayoutJson", "loadToDB", "detectDigitalBorn",
                "upload", "mathpixJsonService", "enhanceLayoutJsonWithMathpixIfPossible",
                "taggingPdf", "exportPageText", "generateAccessibilityReport", "runPipeline");
        List<String> valid = serviceNames == null ? List.of() : serviceNames.stream()
                .filter(validServices::contains)
                .distinct()
                .collect(Collectors.toList());

        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                String insertUser = "INSERT INTO users (username, password_hash, active) VALUES (?, ?, ?)";
                int userId;
                try (PreparedStatement ps = conn.prepareStatement(insertUser, PreparedStatement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, safeUsername);
                    ps.setString(2, passwordHash);
                    ps.setBoolean(3, active);
                    ps.executeUpdate();
                    try (ResultSet rs = ps.getGeneratedKeys()) {
                        if (!rs.next()) throw new SQLException("No generated key for user");
                        userId = rs.getInt(1);
                    }
                }
                if (!valid.isEmpty()) {
                    String insertAccess = "INSERT INTO user_service_access (user_id, service_name) VALUES (?, ?)";
                    try (PreparedStatement ps = conn.prepareStatement(insertAccess)) {
                        for (String sn : valid) {
                            ps.setInt(1, userId);
                            ps.setString(2, sn);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                }
                conn.commit();
                return userId;
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to create user: " + e.getMessage(), e);
        }
    }

    /**
     * Find user by user_id. Returns null if not found.
     */
    public User findByUserId(int userId) {
        String sql = "SELECT user_id, username, password_hash, active FROM users WHERE user_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new User(
                            rs.getInt("user_id"),
                            rs.getString("username"),
                            rs.getString("password_hash"),
                            rs.getBoolean("active")
                    );
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load user: " + e.getMessage(), e);
        }
        return null;
    }

    /**
     * List all users with their roles and services.
     */
    public List<Map<String, Object>> listAllUsers() {
        List<Map<String, Object>> users = new ArrayList<>();
        try (Connection conn = getConnection()) {
            String sql = "SELECT user_id, username, active FROM users ORDER BY username";
            try (PreparedStatement ps = conn.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int userId = rs.getInt("user_id");
                    Map<String, Object> userMap = new LinkedHashMap<>();
                    userMap.put("userId", userId);
                    userMap.put("username", rs.getString("username"));
                    userMap.put("active", rs.getBoolean("active"));
                    userMap.put("roles", findRoleNamesByUserId(userId));
                    userMap.put("services", findServiceNamesByUserId(userId));
                    users.add(userMap);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to list users: " + e.getMessage(), e);
        }
        return users;
    }

    /**
     * Update user's active status.
     */
    public void updateActive(int userId, boolean active) {
        String sql = "UPDATE users SET active = ? WHERE user_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBoolean(1, active);
            ps.setInt(2, userId);
            int updated = ps.executeUpdate();
            if (updated == 0) {
                throw new IllegalArgumentException("User not found: " + userId);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to update active status: " + e.getMessage(), e);
        }
    }

    /**
     * Update user's password hash.
     */
    public void updatePassword(int userId, String passwordHash) {
        if (passwordHash == null || passwordHash.isBlank()) {
            throw new IllegalArgumentException("Password hash is required");
        }
        String sql = "UPDATE users SET password_hash = ? WHERE user_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, passwordHash);
            ps.setInt(2, userId);
            int updated = ps.executeUpdate();
            if (updated == 0) {
                throw new IllegalArgumentException("User not found: " + userId);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to update password: " + e.getMessage(), e);
        }
    }

    /**
     * Replace all service access for a user.
     * Accepts any non-blank service name from the request; the DB CHECK constraint rejects invalid ones.
     * This avoids dropping services (e.g. uploadLayoutJson) when an older backend build has a shorter validServices list.
     */
    public void updateServices(int userId, List<String> serviceNames) {
        List<String> valid = serviceNames == null ? List.of() : serviceNames.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .distinct()
                .collect(Collectors.toList());

        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Delete existing services
                String deleteSql = "DELETE FROM user_service_access WHERE user_id = ?";
                try (PreparedStatement ps = conn.prepareStatement(deleteSql)) {
                    ps.setInt(1, userId);
                    ps.executeUpdate();
                }
                // Insert new services
                if (!valid.isEmpty()) {
                    String insertSql = "INSERT INTO user_service_access (user_id, service_name) VALUES (?, ?)";
                    try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                        for (String sn : valid) {
                            ps.setInt(1, userId);
                            ps.setString(2, sn);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                }
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to update services: " + e.getMessage(), e);
        }
    }

    /**
     * Replace all roles for a user.
     */
    public void updateRoles(int userId, List<String> roleNames) {
        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Delete existing roles
                String deleteSql = "DELETE FROM user_roles WHERE user_id = ?";
                try (PreparedStatement ps = conn.prepareStatement(deleteSql)) {
                    ps.setInt(1, userId);
                    ps.executeUpdate();
                }
                // Insert new roles (look up role_id for each role_name)
                if (roleNames != null && !roleNames.isEmpty()) {
                    String insertSql = "INSERT INTO user_roles (user_id, role_id) " +
                            "SELECT ?, role_id FROM roles WHERE role_name = ?";
                    try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                        for (String roleName : roleNames) {
                            if (roleName != null && !roleName.isBlank()) {
                                ps.setInt(1, userId);
                                ps.setString(2, roleName.trim());
                                ps.addBatch();
                            }
                        }
                        ps.executeBatch();
                    }
                }
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to update roles: " + e.getMessage(), e);
        }
    }
}
