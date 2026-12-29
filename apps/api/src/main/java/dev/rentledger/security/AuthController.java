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
    public record RefreshRequest(@NotBlank @Size(max = 2000) String refreshToken) {}
    public record PasswordRequest(@NotBlank @Size(max = 200) String currentPassword, @NotNull @Size(min = 8, max = 200) String newPassword) {}
    public record ResetRequest(@NotBlank @Size(max = 40) String resetCode, @NotNull @Size(min = 8, max = 200) String newPassword) {}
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
    public AuthService.AuthTokens login(@Valid @RequestBody LoginRequest req, HttpServletRequest request) {
        return authService.login(req.email(), req.password(), request.getRemoteAddr());
    }

    @PostMapping("/v1/auth/refresh")
    public AuthService.AuthTokens refresh(@Valid @RequestBody RefreshRequest req) {
        return authService.refresh(req.refreshToken());
    }

    /** With the refresh token, because the access token may have expired. Says nothing about whether there was such a session. */
    @PostMapping("/v1/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody RefreshRequest req) {
        authService.logout(req.refreshToken());
    }

    @PostMapping("/v1/auth/logout-everywhere")
    @RequireRole("TENANT")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logoutEverywhere(HttpServletRequest request) {
        authService.logoutEverywhere(principal(request).userId());
    }

    @PostMapping("/v1/auth/password")
    @RequireRole("TENANT")
    public AuthService.AuthTokens changePassword(@Valid @RequestBody PasswordRequest req, HttpServletRequest request) {
        return authService.changePassword(principal(request).userId(), req.currentPassword(), req.newPassword(), request.getRemoteAddr());
    }

    @PostMapping("/v1/auth/reset-password")
    public AuthService.AuthTokens resetPassword(@Valid @RequestBody ResetRequest req, HttpServletRequest request) {
        return authService.resetPassword(req.resetCode(), req.newPassword(), request.getRemoteAddr());
    }

    @PostMapping("/v1/accounts/{id}/reset-code")
    @RequireRole("LANDLORD")
    @ResponseStatus(HttpStatus.CREATED)
    public PasswordResets.ResetCode createResetCode(@PathVariable UUID id, HttpServletRequest request) {
        return authService.createResetCode(id, principal(request));
    }

    @GetMapping("/v1/accounts")
    @RequireRole("LANDLORD")
    public Map<String, Object> accounts(HttpServletRequest request) {
        return Map.of("accounts", authService.accounts(principal(request).organizationId()));
    }

    @PostMapping("/v1/accounts/{id}/close")
    @RequireRole("LANDLORD")
    public Map<String, Object> closeAccount(@PathVariable UUID id, HttpServletRequest request) {
        return Map.of("account", authService.setAccess(id, false, principal(request)));
    }

    @PostMapping("/v1/accounts/{id}/reopen")
    @RequireRole("LANDLORD")
    public Map<String, Object> reopenAccount(@PathVariable UUID id, HttpServletRequest request) {
        return Map.of("account", authService.setAccess(id, true, principal(request)));
    }

    @GetMapping("/v1/auth/me")
    @RequireRole("TENANT")
    public Map<String, Object> me(HttpServletRequest request) {
        return Map.of("user", authService.me(principal(request).userId()));
    }

    @PostMapping("/v1/auth/redeem")
    @RequireRole("TENANT")
    public Map<String, Object> redeem(@Valid @RequestBody RedeemRequest req, HttpServletRequest request) {
        return Map.of("user", authService.redeem(principal(request), req.inviteCode()));
    }

    @PostMapping("/v1/invitations")
    @RequireRole("LANDLORD")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthService.NewInvitation invite(@Valid @RequestBody InviteRequest req, HttpServletRequest request) {
        return authService.invite(req.role(), req.leaseId(), principal(request));
    }

    @GetMapping("/v1/audit-logs")
    @RequireRole("ACCOUNTANT")
    public Map<String, Object> auditLogs(HttpServletRequest request) {
        return Map.of("logs", authService.recentAuditLogs(principal(request).organizationId()));
    }
}
