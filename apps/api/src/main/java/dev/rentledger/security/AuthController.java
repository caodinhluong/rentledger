package dev.rentledger.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
public class AuthController {

    public record RegisterRequest(String name, String email, String password, String unitCode) {}
    public record LoginRequest(String email, String password) {}
    public record RefreshRequest(String refreshToken) {}

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/v1/auth/register")
    public ResponseEntity<?> register(@RequestBody RegisterRequest req) {
        if (req.email() == null || req.email().isBlank() || req.password() == null || req.password().length() < 6 || req.name() == null || req.name().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Valid name, email, and password (>= 6 chars) are required"));
        }
        try {
            return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(req.name(), req.email(), req.password(), req.unitCode()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/v1/auth/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest req) {
        if (req.email() == null || req.password() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "email and password are required"));
        }
        try {
            return ResponseEntity.ok(authService.login(req.email(), req.password()));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/v1/auth/refresh")
    public ResponseEntity<?> refresh(@RequestBody RefreshRequest req) {
        try {
            return ResponseEntity.ok(authService.refresh(req.refreshToken()));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/v1/auth/me")
    @RequireRole("TENANT")
    public ResponseEntity<?> me(HttpServletRequest request) {
        AuthPrincipal p = (AuthPrincipal) request.getAttribute(AuthInterceptor.ATTR_PRINCIPAL);
        return ResponseEntity.ok(Map.of("user", new AuthService.UserDto(p.userId(), p.email(), p.name(), p.role(), p.unitCode())));
    }

    @GetMapping("/v1/audit-logs")
    @RequireRole("ACCOUNTANT")
    public Map<String, Object> auditLogs() {
        return Map.of("logs", authService.recentAuditLogs());
    }
}
