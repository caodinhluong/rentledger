package dev.rentledger.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
public class AuthController {

    public record RegisterRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Email @Size(max = 250) String email,
            @NotNull @Size(min = 8, max = 200) String password,
            @NotBlank @Size(max = 40) String inviteCode
    ) {}
    public record LoginRequest(@NotBlank @Size(max = 250) String email, @NotBlank @Size(max = 200) String password) {}
    public record RefreshRequest(@NotBlank String refreshToken) {}
    public record InviteRequest(@NotNull @Pattern(regexp = "TENANT|ACCOUNTANT") String role, UUID leaseId) {}
    public record RedeemRequest(@NotBlank @Size(max = 40) String inviteCode) {}

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    private static AuthPrincipal principal(HttpServletRequest request) {
        return (AuthPrincipal) request.getAttribute(AuthInterceptor.ATTR_PRINCIPAL);
    }

    @PostMapping("/v1/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthService.AuthTokens register(@Valid @RequestBody RegisterRequest req) {
        return authService.register(req.name(), req.email(), req.password(), req.inviteCode());
    }

    @PostMapping("/v1/auth/login")
    public AuthService.AuthTokens login(@Valid @RequestBody LoginRequest req) {
        return authService.login(req.email(), req.password());
    }

    @PostMapping("/v1/auth/refresh")
    public AuthService.AuthTokens refresh(@Valid @RequestBody RefreshRequest req) {
        return authService.refresh(req.refreshToken());
    }

    @GetMapping("/v1/auth/me")
    @RequireRole("TENANT")
    public Map<String, Object> me(HttpServletRequest request) {
        return Map.of("user", authService.me(principal(request).userId()));
    }

    @PostMapping("/v1/auth/redeem")
    @RequireRole("TENANT")
    public Map<String, Object> redeem(@Valid @RequestBody RedeemRequest req, HttpServletRequest request) {
        return Map.of("user", authService.redeem(principal(request).userId(), req.inviteCode()));
    }

    @PostMapping("/v1/invitations")
    @RequireRole("LANDLORD")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthService.NewInvitation invite(@Valid @RequestBody InviteRequest req, HttpServletRequest request) {
        return authService.invite(req.role(), req.leaseId(), principal(request).email());
    }

    @GetMapping("/v1/audit-logs")
    @RequireRole("ACCOUNTANT")
    public Map<String, Object> auditLogs() {
        return Map.of("logs", authService.recentAuditLogs());
    }
}
