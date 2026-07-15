package edu.rice.mea.icr.controller;

import edu.rice.mea.icr.auth.IcrUserDetails;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Returns current user for the SPA to detect login state.
 */
@RestController
@RequestMapping("/api")
public class AuthController {

    @GetMapping("/me")
    public ResponseEntity<Map<String, Object>> me(@AuthenticationPrincipal IcrUserDetails user) {
        if (user == null) {
            return ResponseEntity.status(401).build();
        }
        List<String> roles = user.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith("ROLE_"))
                .map(a -> a.substring(5).toLowerCase())
                .collect(Collectors.toList());
        List<String> services = user.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith("SERVICE_"))
                .map(a -> a.substring(8)) // Remove "SERVICE_" prefix
                .collect(Collectors.toList());
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("username", user.getUsername());
        response.put("userId", user.getUserId());
        response.put("roles", roles);
        response.put("services", services);
        return ResponseEntity.ok(response);
    }
}
