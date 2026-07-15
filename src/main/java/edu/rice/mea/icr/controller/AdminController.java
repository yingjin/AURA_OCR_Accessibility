package edu.rice.mea.icr.controller;

import edu.rice.mea.icr.auth.UserAuthRepository;
import edu.rice.mea.icr.service.JobService;
import edu.rice.mea.icr.service.UsageLogService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin-only endpoints. Requires role ADMIN (UserRoles entry for role "admin").
 */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
@CrossOrigin(origins = "http://localhost:5173")
public class AdminController {

    private final UserAuthRepository userAuthRepository;
    private final PasswordEncoder passwordEncoder;
    private final JobService jobService;
    private final UsageLogService usageLogService;

    public AdminController(UserAuthRepository userAuthRepository, PasswordEncoder passwordEncoder, JobService jobService, UsageLogService usageLogService) {
        this.userAuthRepository = userAuthRepository;
        this.passwordEncoder = passwordEncoder;
        this.jobService = jobService;
        this.usageLogService = usageLogService;
    }

    /**
     * Create a new user. Password is hashed with bcrypt before storing.
     * Body: { "username": string, "password": string, "active": boolean (optional, default true), "serviceNames": string[] (optional) }
     */
    @PostMapping("/users")
    public ResponseEntity<?> createUser(@RequestBody Map<String, Object> body) {
        String username = (String) body.get("username");
        String password = (String) body.get("password");
        Boolean activeObj = (Boolean) body.get("active");
        boolean active = activeObj == null || activeObj;
        List<String> serviceNames = new ArrayList<>();
        Object snObj = body.get("serviceNames");
        if (snObj instanceof List) {
            for (Object o : (List<?>) snObj) {
                if (o != null) serviceNames.add(o.toString());
            }
        }

        if (username == null || username.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Username is required"));
        }
        if (password == null || password.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Password is required"));
        }

        final String safeUsername;
        try {
            safeUsername = edu.rice.mea.icr.auth.UsernameRules.requireValid(username);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }

        try {
            String passwordHash = passwordEncoder.encode(password);
            int userId = userAuthRepository.createUser(safeUsername, passwordHash, active, serviceNames);
            return ResponseEntity.ok(Map.of(
                    "userId", userId,
                    "username", safeUsername,
                    "active", active,
                    "message", "User created"
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * List all users with their roles and services.
     */
    @GetMapping("/users")
    public ResponseEntity<List<Map<String, Object>>> listUsers() {
        List<Map<String, Object>> users = userAuthRepository.listAllUsers();
        return ResponseEntity.ok(users);
    }

    /**
     * Update a user. Supports partial updates: active, password, serviceNames, roleNames.
     * Body: { "active": boolean (optional), "password": string (optional), "serviceNames": string[] (optional), "roleNames": string[] (optional) }
     */
    @PatchMapping("/users/{userId}")
    public ResponseEntity<?> updateUser(
            @PathVariable int userId,
            @RequestBody Map<String, Object> body) {
        try {
            // Verify user exists
            if (userAuthRepository.findByUserId(userId) == null) {
                return ResponseEntity.notFound().build();
            }

            // Update active status if provided
            if (body.containsKey("active")) {
                Boolean activeObj = (Boolean) body.get("active");
                if (activeObj != null) {
                    userAuthRepository.updateActive(userId, activeObj);
                }
            }

            // Update password if provided
            if (body.containsKey("password")) {
                String password = (String) body.get("password");
                if (password != null && !password.isBlank()) {
                    String passwordHash = passwordEncoder.encode(password);
                    userAuthRepository.updatePassword(userId, passwordHash);
                }
            }

            // Update services if provided
            if (body.containsKey("serviceNames")) {
                List<String> serviceNames = new ArrayList<>();
                Object snObj = body.get("serviceNames");
                if (snObj instanceof List) {
                    for (Object o : (List<?>) snObj) {
                        if (o != null) serviceNames.add(o.toString());
                    }
                }
                userAuthRepository.updateServices(userId, serviceNames);
            }

            // Update roles if provided
            if (body.containsKey("roleNames")) {
                List<String> roleNames = new ArrayList<>();
                Object rnObj = body.get("roleNames");
                if (rnObj instanceof List) {
                    for (Object o : (List<?>) rnObj) {
                        if (o != null) roleNames.add(o.toString());
                    }
                }
                userAuthRepository.updateRoles(userId, roleNames);
            }

            // Return updated user
            Map<String, Object> updated = new LinkedHashMap<>();
            updated.put("userId", userId);
            updated.put("username", userAuthRepository.findUsernameByUserId(userId));
            updated.put("active", userAuthRepository.findByUserId(userId).isActive());
            updated.put("roles", userAuthRepository.findRoleNamesByUserId(userId));
            updated.put("services", userAuthRepository.findServiceNamesByUserId(userId));
            updated.put("message", "User updated");

            return ResponseEntity.ok(updated);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", "Update failed: " + e.getMessage()));
        }
    }

    /**
     * List all jobs with job ID, username, service name, status. For admin monitoring.
     * Optional query params: startDate (YYYY-MM-DD), endDate (YYYY-MM-DD).
     * If dates are provided, returns historical jobs from UsageLog table.
     * If no dates, returns in-memory jobs (current session).
     */
    @GetMapping("/jobs")
    public ResponseEntity<?> listJobs(
            @RequestParam(value = "startDate", required = false) String startDateStr,
            @RequestParam(value = "endDate", required = false) String endDateStr) {
        
        LocalDate startDate = null;
        LocalDate endDate = null;
        
        if (startDateStr != null && !startDateStr.isBlank()) {
            try {
                startDate = LocalDate.parse(startDateStr, DateTimeFormatter.ISO_DATE);
            } catch (Exception e) {
                return ResponseEntity.badRequest().body(Map.of("error", "Invalid startDate format. Use YYYY-MM-DD"));
            }
        }
        if (endDateStr != null && !endDateStr.isBlank()) {
            try {
                endDate = LocalDate.parse(endDateStr, DateTimeFormatter.ISO_DATE);
            } catch (Exception e) {
                return ResponseEntity.badRequest().body(Map.of("error", "Invalid endDate format. Use YYYY-MM-DD"));
            }
        }
        
        List<Map<String, Object>> result = new ArrayList<>();
        
        // If date filters provided, use historical jobs from UsageLog
        if (startDate != null || endDate != null) {
            List<Map<String, Object>> historicalJobs = usageLogService.getHistoricalJobs(startDate, endDate);
            for (Map<String, Object> job : historicalJobs) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("jobId", job.get("jobId"));
                Integer userId = (Integer) job.get("userId");
                m.put("userId", userId);
                m.put("username", userId != null ? userAuthRepository.findUsernameByUserId(userId) : null);
                m.put("serviceName", job.get("serviceName"));
                m.put("projectName", job.get("projectName"));
                m.put("status", job.get("status"));
                m.put("createdAt", job.get("createdAt"));
                m.put("completedAt", job.get("completedAt"));
                m.put("isHistorical", true);
                m.put("files", job.get("files")); // Include file list from historical data
                result.add(m);
            }
        } else {
            // Default: in-memory jobs
            for (JobService.Job job : jobService.listAllJobs()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("jobId", job.jobId);
                m.put("userId", job.userId);
                m.put("username", userAuthRepository.findUsernameByUserId(job.userId));
                m.put("serviceName", job.serviceName);
                m.put("projectName", job.projectName);
                m.put("status", job.status.name().toLowerCase());
                m.put("createdAt", job.createdAt.toString());
                m.put("completedAt", job.completedAt != null ? job.completedAt.toString() : null);
                m.put("isHistorical", false);
                result.add(m);
            }
        }
        
        return ResponseEntity.ok(result);
    }

    /**
     * Get job details including error message and output (logs). For admin.
     */
    @GetMapping("/jobs/{jobId}")
    public ResponseEntity<?> getJobDetail(@PathVariable String jobId) {
        JobService.Job job = jobService.getJob(jobId);
        if (job == null) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jobId", job.jobId);
        m.put("userId", job.userId);
        m.put("username", userAuthRepository.findUsernameByUserId(job.userId));
        m.put("serviceName", job.serviceName);
        m.put("projectName", job.projectName);
        m.put("status", job.status.name().toLowerCase());
        m.put("error", job.errorMessage);
        m.put("outputFiles", job.outputFiles);
        m.put("createdAt", job.createdAt.toString());
        m.put("completedAt", job.completedAt != null ? job.completedAt.toString() : null);
        return ResponseEntity.ok(m);
    }
}
