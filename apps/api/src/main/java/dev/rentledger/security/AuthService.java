package dev.rentledger.security;

import dev.rentledger.entity.AppUser;
import dev.rentledger.entity.AuditLog;
import dev.rentledger.repo.AppUserRepository;
import dev.rentledger.repo.AuditLogRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class AuthService {

    private static final long ACCESS_TTL_SEC = 3600L;
    private static final long REFRESH_TTL_SEC = 7 * 86400L;

    public record UserDto(UUID id, String email, String name, String role, String unitCode) {}
    public record AuthTokens(String accessToken, String refreshToken, UserDto user) {}

    private final AppUserRepository userRepo;
    private final AuditLogRepository auditRepo;
    private final String jwtSecret;

    public AuthService(
            AppUserRepository userRepo,
            AuditLogRepository auditRepo,
            @Value("${rentledger.jwt-secret:rentledger-dev-jwt-secret-change-me}") String jwtSecret
    ) {
        this.userRepo = userRepo;
        this.auditRepo = auditRepo;
        this.jwtSecret = jwtSecret;
    }

    public String getJwtSecret() {
        return jwtSecret;
    }

    public void seedDemoUsers() {
        createUserIfMissing("landlord@rentledger.dev", "Building Landlord", "LANDLORD", null, "rentledger123");
        createUserIfMissing("accountant@rentledger.dev", "Finance Accountant", "ACCOUNTANT", null, "rentledger123");
        createUserIfMissing("tenant@rentledger.dev", "Vu Thi Mai Anh (P302)", "TENANT", "P302", "rentledger123");
    }

    private void createUserIfMissing(String email, String name, String role, String unitCode, String password) {
        if (userRepo.findByEmail(email).isPresent()) return;
        AppUser u = new AppUser();
        u.setEmail(email);
        u.setName(name);
        u.setRole(role);
        u.setUnitCode(unitCode);
        u.setPasswordHash(AuthCrypto.hashPassword(password));
        userRepo.save(u);
    }

    private AuthTokens issueTokens(AppUser u) {
        String access = AuthCrypto.signJwt(
                u.getId().toString(), u.getEmail(), u.getName(), u.getRole(), u.getUnitCode(),
                "access", ACCESS_TTL_SEC, jwtSecret
        );
        String refresh = AuthCrypto.signJwt(
                u.getId().toString(), u.getEmail(), u.getName(), u.getRole(), u.getUnitCode(),
                "refresh", REFRESH_TTL_SEC, jwtSecret
        );
        return new AuthTokens(access, refresh, new UserDto(u.getId(), u.getEmail(), u.getName(), u.getRole(), u.getUnitCode()));
    }

    public AuthTokens register(String name, String email, String password, String unitCode) {
        String cleanEmail = email.trim().toLowerCase();
        if (userRepo.findByEmail(cleanEmail).isPresent()) {
            throw new IllegalStateException("Email already registered");
        }
        AppUser u = new AppUser();
        u.setEmail(cleanEmail);
        u.setName(name.trim());
        u.setRole("TENANT");
        u.setUnitCode(unitCode != null && !unitCode.isBlank() ? unitCode.trim().toUpperCase() : "P302");
        u.setPasswordHash(AuthCrypto.hashPassword(password));
        return issueTokens(userRepo.save(u));
    }

    public AuthTokens login(String email, String password) {
        AppUser u = userRepo.findByEmail(email.trim().toLowerCase())
                .orElseThrow(() -> new SecurityException("Invalid email or password"));
        if (!AuthCrypto.verifyPassword(password, u.getPasswordHash())) {
            throw new SecurityException("Invalid email or password");
        }
        return issueTokens(u);
    }

    public AuthTokens refresh(String refreshToken) {
        AuthCrypto.JwtClaims claims = AuthCrypto.verifyJwt(refreshToken, jwtSecret)
                .filter(c -> "refresh".equals(c.kind()))
                .orElseThrow(() -> new SecurityException("Invalid or expired refresh token"));
        AppUser u = userRepo.findById(UUID.fromString(claims.sub()))
                .orElseThrow(() -> new SecurityException("Account not found"));
        return issueTokens(u);
    }

    public Optional<AuthPrincipal> parseAccessToken(String token) {
        return AuthCrypto.verifyJwt(token, jwtSecret)
                .filter(c -> "access".equals(c.kind()))
                .map(c -> new AuthPrincipal(UUID.fromString(c.sub()), c.email(), c.name(), c.role(), c.unitCode()));
    }

    public void recordAudit(String actorEmail, String action, String resourceType, String resourceId, String detail) {
        AuditLog log = new AuditLog();
        log.setActorEmail(actorEmail != null ? actorEmail : "system");
        log.setAction(action);
        log.setResourceType(resourceType);
        log.setResourceId(resourceId);
        log.setDetail(detail != null ? detail : "");
        auditRepo.save(log);
    }

    public List<AuditLog> recentAuditLogs() {
        return auditRepo.findTop50ByOrderByCreatedAtDesc();
    }
}
