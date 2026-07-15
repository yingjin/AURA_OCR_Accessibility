package edu.rice.mea.icr.db;

/**
 * User record from the Users table (login with username + password_hash).
 */
public class User {
    private final int userId;
    private final String username;
    private final String passwordHash;
    private final boolean active;

    public User(int userId, String username, String passwordHash, boolean active) {
        this.userId = userId;
        this.username = username;
        this.passwordHash = passwordHash;
        this.active = active;
    }

    public int getUserId() {
        return userId;
    }

    public String getUsername() {
        return username;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public boolean isActive() {
        return active;
    }
}
