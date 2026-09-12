package edu.rice.mea.icr.auth;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/**
 * Creates or updates an admin user in the database using the app's BCryptPasswordEncoder.
 * Reads DB config from application.properties (same as the main app).
 *
 * Run from project root: mvn -q exec:java -Dexec.mainClass="edu.rice.mea.icr.auth.CreateAdminUtil" -Dexec.args="username password"
 * Or use bin/createAdmin.sh
 *
 * Config is loaded from (in order):
 * - System property -Dconfig=/path/to/application.properties
 * - ./src/main/resources/application.properties
 * - ./application.properties
 * - classpath:application.properties
 */
public class CreateAdminUtil {

    private static final int BCRYPT_STRENGTH = 12;
    private static final List<String> SERVICES = Arrays.asList(
            "getOCR", "getSearchablePDF", "getAzureSearchablePDF", "getLayoutJson", "loadToDB", "detectDigitalBorn",
            "upload", "mathpixJsonService", "enhanceLayoutJsonWithMathpixIfPossible",
            "taggingPdf", "exportPageText", "generateAccessibilityReport", "runPipeline"
    );

    public static void main(String[] args) {
        String username;
        String password;

        if (args.length >= 2) {
            username = args[0].trim();
            password = args[1] != null ? args[1].trim() : "";
        } else {
            System.err.println("Usage: CreateAdminUtil <username> <password>");
            System.err.println("Example: CreateAdminUtil icrtest mySecurePassword");
            System.err.println("Uses doci.url, doci.username, doci.password from application.properties");
            System.exit(1);
            return;
        }

        if (username.isEmpty()) {
            System.err.println("Username must not be empty.");
            System.exit(1);
            return;
        }
        try {
            username = UsernameRules.requireValid(username);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        }
        if (password == null || password.isEmpty()) {
            System.err.println("Password must not be empty.");
            System.exit(1);
            return;
        }

        Properties props = loadProperties();
        // Env vars override application.properties (useful when file has wrong/stale password)
        String url = System.getenv("DOCI_URL");
        if (url == null || url.isBlank()) url = props.getProperty("doci.url");
        String dbUser = System.getenv("DOCI_USERNAME");
        if (dbUser == null || dbUser.isBlank()) dbUser = props.getProperty("doci.username");
        String dbPassword = System.getenv("DOCI_PASSWORD");
        if (dbPassword == null) dbPassword = props.getProperty("doci.password");
        if (dbPassword == null) dbPassword = "";
        dbPassword = dbPassword.trim();  // avoid trailing-space auth failures

        if (url == null || url.isBlank()) {
            System.err.println("doci.url not found. Set DOCI_URL or add to application.properties");
            System.exit(1);
            return;
        }
        if (dbUser == null || dbUser.isBlank()) {
            System.err.println("doci.username not found. Set DOCI_USERNAME or add to application.properties");
            System.exit(1);
            return;
        }

        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(BCRYPT_STRENGTH);
        String hash = encoder.encode(password);

        System.out.println("Creating/updating admin user: " + username);
        System.out.println("Connecting as DB user: " + dbUser + " to " + url.replaceAll(":[^:@]+@", ":****@"));
        if (System.getenv("DOCI_PASSWORD") != null) {
            System.out.println("(Using DOCI_PASSWORD from environment, length=" + dbPassword.length() + ")");
        } else {
            System.out.println("(Password from config file, length=" + dbPassword.length() + ")");
        }

        try (Connection conn = DriverManager.getConnection(url, dbUser, dbPassword)) {
            conn.setAutoCommit(false);
            try {
                ensureAdminRole(conn);
                upsertUser(conn, username, hash);
                int userId = getUserId(conn, username);
                grantAdminRole(conn, userId);
                grantAllServices(conn, userId);
                conn.commit();
                System.out.println("Done. User '" + username + "' is now an admin with all services.");
                System.out.println("Log in with username='" + username + "' and the password you just provided (NOT the pcast DB password).");
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            System.err.println("Database error: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static Properties loadProperties() {
        Properties p = new Properties();
        String configPath = System.getProperty("config");
        if (configPath != null && !configPath.isBlank()) {
            Path path = Paths.get(configPath).toAbsolutePath();
            if (Files.isRegularFile(path)) {
                try (InputStream in = Files.newInputStream(path)) {
                    p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
                    System.out.println("Config loaded from: " + path);
                    return p;
                } catch (IOException e) {
                    System.err.println("Could not load " + configPath + ": " + e.getMessage());
                }
            }
        }
        Path[] candidates = {
                Paths.get("src/main/resources/application.properties"),
                Paths.get("application.properties"),
        };
        for (Path path : candidates) {
            Path abs = path.toAbsolutePath().normalize();
            if (Files.isRegularFile(abs)) {
                try (InputStream in = Files.newInputStream(abs)) {
                    p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
                    System.out.println("Config loaded from: " + abs);
                    return p;
                } catch (IOException e) {
                    System.err.println("Could not load " + path + ": " + e.getMessage());
                }
            }
        }
        try (InputStream in = CreateAdminUtil.class.getResourceAsStream("/application.properties")) {
            if (in != null) {
                p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
                System.out.println("Config loaded from: classpath:/application.properties");
                return p;
            }
        } catch (IOException e) {
            // ignore
        }
        return p;
    }

    private static void ensureAdminRole(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO roles (role_name) VALUES ('admin') ON CONFLICT (role_name) DO NOTHING")) {
            ps.executeUpdate();
        }
    }

    private static void upsertUser(Connection conn, String username, String hash) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO users (username, password_hash, active) VALUES (?, ?, true) " +
                        "ON CONFLICT (username) DO UPDATE SET password_hash = EXCLUDED.password_hash, active = true")) {
            ps.setString(1, username);
            ps.setString(2, hash);
            ps.executeUpdate();
        }
    }

    private static int getUserId(Connection conn, String username) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT user_id FROM users WHERE username = ?")) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt("user_id");
                }
            }
        }
        throw new SQLException("User not found after insert: " + username);
    }

    private static void grantAdminRole(Connection conn, int userId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO user_roles (user_id, role_id) " +
                        "SELECT ?, role_id FROM roles WHERE role_name = 'admin' " +
                        "ON CONFLICT (user_id, role_id) DO NOTHING")) {
            ps.setInt(1, userId);
            ps.executeUpdate();
        }
    }

    private static void grantAllServices(Connection conn, int userId) throws SQLException {
        for (String service : SERVICES) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO user_service_access (user_id, service_name) VALUES (?, ?) " +
                            "ON CONFLICT (user_id, service_name) DO NOTHING")) {
                ps.setInt(1, userId);
                ps.setString(2, service);
                ps.executeUpdate();
            }
        }
    }
}
