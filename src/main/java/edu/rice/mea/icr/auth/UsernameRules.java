package edu.rice.mea.icr.auth;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Pattern;

/**
 * Usernames become filesystem directory names under {@code doci.baseDIR}, so they
 * must be simple path segments — never absolute paths, file names, or traversals.
 */
public final class UsernameRules {

    /** Letters, digits, underscore, hyphen; 1–64 chars; must start with alphanumeric. */
    private static final Pattern VALID =
            Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$");

    private UsernameRules() {}

    /**
     * @return trimmed username
     * @throws IllegalArgumentException if invalid
     */
    public static String requireValid(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Username is required");
        }
        String u = username.trim();
        if (u.contains("/") || u.contains("\\") || u.contains("..")) {
            throw new IllegalArgumentException(
                    "Username cannot be a file path (no / or \\). Use a short login name like 'jsmith'.");
        }
        if (!VALID.matcher(u).matches()) {
            throw new IllegalArgumentException(
                    "Username must be 1–64 characters: letters, digits, underscore, or hyphen "
                            + "(e.g. jsmith, icrtest). No spaces, dots, or file paths.");
        }
        return u;
    }

    /** True if {@code username} is safe to use as a single path segment under baseDIR. */
    public static boolean isValid(String username) {
        try {
            requireValid(username);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Resolves {@code baseDir/username} and verifies the result stays under {@code baseDir}.
     * Never use {@code Paths.get(baseDir, username)} alone — an absolute {@code username}
     * would ignore {@code baseDir} on the JVM.
     */
    public static Path resolveUserDir(String baseDir, String username) {
        if (baseDir == null || baseDir.isBlank()) {
            throw new IllegalArgumentException("baseDIR is not configured");
        }
        String u = requireValid(username);
        Path base = Paths.get(baseDir).toAbsolutePath().normalize();
        Path userDir = base.resolve(u).normalize();
        if (!userDir.startsWith(base)) {
            throw new IllegalArgumentException("Username resolves outside baseDIR");
        }
        return userDir;
    }
}
