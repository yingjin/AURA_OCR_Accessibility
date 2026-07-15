package edu.rice.mea.icr.auth;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * UserDetails implementation with authorities from Roles (ROLE_admin, etc.) and UserServiceAccess (SERVICE_getOCR, etc.).
 */
public class IcrUserDetails implements UserDetails {

    private final int userId;
    private final String username;
    private final String passwordHash;
    private final boolean active;
    private final Collection<? extends GrantedAuthority> authorities;

    /**
     * @param roleNames role names from UserRoles (e.g. "admin") — stored as ROLE_admin for hasRole('ADMIN')
     * @param serviceNames service names from UserServiceAccess (e.g. "getOCR") — stored as SERVICE_getOCR
     */
    public IcrUserDetails(int userId, String username, String passwordHash, boolean active,
                          List<String> roleNames, List<String> serviceNames) {
        this.userId = userId;
        this.username = username;
        this.passwordHash = passwordHash;
        this.active = active;
        List<GrantedAuthority> auths = new ArrayList<>();
        if (roleNames != null) {
            for (String r : roleNames) {
                if (r != null && !r.isBlank()) {
                    auths.add(new SimpleGrantedAuthority("ROLE_" + r.toUpperCase()));
                }
            }
        }
        if (serviceNames != null) {
            for (String s : serviceNames) {
                if (s != null && !s.isBlank()) {
                    auths.add(new SimpleGrantedAuthority("SERVICE_" + s));
                }
            }
        }
        this.authorities = Collections.unmodifiableList(auths);
    }

    public int getUserId() {
        return userId;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return active;
    }
}
