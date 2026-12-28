package dev.rentledger.security;

import dev.rentledger.config.RentLedgerProperties;
import dev.rentledger.entity.AppUser;
import dev.rentledger.entity.AuditLog;
import dev.rentledger.entity.Invitation;
import dev.rentledger.entity.UnitLease;
import dev.rentledger.repo.AppUserRepository;
import dev.rentledger.repo.AuditLogRepository;
import dev.rentledger.repo.InvitationRepository;
import dev.rentledger.repo.UnitLeaseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class AuthService {

    private static final long ACCESS_TTL_SEC = 3600L;
    private static final long REFRESH_TTL_SEC = 7 * 86400L;
    private static final Duration INVITATION_TTL = Duration.ofDays(7);
    private static final int MIN_ADMIN_PASSWORD = 12;

    private static final String DEMO_PASSWORD = "rentledger123";
    private static final String DEMO_TENANT = "tenant@rentledger.dev";
    private static final Set<String> DEMO_EMAILS = Set.of("landlord@rentledger.dev", "accountant@rentledger.dev", DEMO_TENANT);

    public record UserDto(UUID id, String email, String name, String role, UUID leaseId, String unitCode) {}
    public record AuthTokens(String accessToken, String refreshToken, UserDto user) {}
    public record NewInvitation(String code, String role, UUID leaseId, Instant expiresAt) {}

    private final AppUserRepository userRepo;
    private final AuditLogRepository auditRepo;
    private final InvitationRepository invitationRepo;
    private final UnitLeaseRepository leaseRepo;
    private final RentLedgerProperties props;

    public AuthService(
            AppUserRepository userRepo,
            AuditLogRepository auditRepo,
            InvitationRepository invitationRepo,
            UnitLeaseRepository leaseRepo,
            RentLedgerProperties props
    ) {
        this.userRepo = userRepo;
        this.auditRepo = auditRepo;
        this.invitationRepo = invitationRepo;
        this.leaseRepo = leaseRepo;
        this.props = props;
    }

    public void seedDemoUsers() {
        createUserIfMissing("landlord@rentledger.dev", "Building Landlord", "LANDLORD", DEMO_PASSWORD);
        createUserIfMissing("accountant@rentledger.dev", "Finance Accountant", "ACCOUNTANT", DEMO_PASSWORD);
        createUserIfMissing(DEMO_TENANT, "Vu Thi Mai Anh (P302)", "TENANT", DEMO_PASSWORD);
    }

    public void assignDemoTenant(UUID leaseId) {
        userRepo.findByEmail(DEMO_TENANT).filter(u -> u.getLeaseId() == null).ifPresent(u -> {
            u.setLeaseId(leaseId);
            userRepo.save(u);
        });
    }

    public boolean hasLandlord() {
        return userRepo.findByRole("LANDLORD").stream().anyMatch(this::maySignIn);
    }

    public boolean createFirstLandlord(String rawEmail, String password) {
        String email = cleanEmail(rawEmail);
        if (DEMO_EMAILS.contains(email)) {
            throw new IllegalStateException("RENTLEDGER_ADMIN_EMAIL is the address of a demo account. Please use another one");
        }
        if (userRepo.findByEmail(email).isPresent()) return false;
        if (password == null || password.length() < MIN_ADMIN_PASSWORD || DEMO_PASSWORD.equals(password)) {
            throw new IllegalStateException("RENTLEDGER_ADMIN_PASSWORD must have at least " + MIN_ADMIN_PASSWORD + " characters");
        }
        return createUserIfMissing(email, "Landlord", "LANDLORD", password);
    }

    private boolean createUserIfMissing(String email, String name, String role, String password) {
        if (userRepo.findByEmail(email).isPresent()) return false;
        userRepo.save(newUser(email, name, role, null, password));
        return true;
    }

    private static AppUser newUser(String email, String name, String role, UUID leaseId, String password) {
        AppUser u = new AppUser();
        u.setEmail(email);
        u.setName(name);
        u.setRole(role);
        u.setLeaseId(leaseId);
        u.setPasswordHash(AuthCrypto.hashPassword(password));
        return u;
    }

    private static String cleanEmail(String email) {
        return email.trim().toLowerCase();
    }

    /** The password of the demo accounts is public, and a database can outlive the demo. */
    private boolean maySignIn(AppUser u) {
        return props.isDemo() || !DEMO_EMAILS.contains(u.getEmail());
    }

    private AuthTokens issueTokens(AppUser u) {
        String id = u.getId().toString();
        String access = AuthCrypto.signJwt(id, u.getEmail(), u.getName(), u.getRole(), "access", ACCESS_TTL_SEC, props.jwtSecret());
        String refresh = AuthCrypto.signJwt(id, u.getEmail(), u.getName(), u.getRole(), "refresh", REFRESH_TTL_SEC, props.jwtSecret());
        return new AuthTokens(access, refresh, toDto(u));
    }

    private UserDto toDto(AppUser u) {
        String unitCode = u.getLeaseId() == null ? null : leaseRepo.findById(u.getLeaseId()).map(UnitLease::getUnitCode).orElse(null);
        return new UserDto(u.getId(), u.getEmail(), u.getName(), u.getRole(), u.getLeaseId(), unitCode);
    }

    /** The code is shown once. The database only knows its hash. */
    @Transactional
    public NewInvitation invite(String role, UUID leaseId, String actorEmail) {
        String unit = "";
        if ("TENANT".equals(role)) {
            if (leaseId == null) throw new IllegalArgumentException("leaseId is required to invite a tenant");
            UnitLease lease = leaseRepo.findById(leaseId).orElseThrow(() -> new IllegalArgumentException("Lease not found"));
            if (!lease.isActive()) throw new IllegalStateException("Lease " + lease.getUnitCode() + " is already settled");
            unit = " for " + lease.getUnitCode();
        } else if (leaseId != null) {
            throw new IllegalArgumentException("Only a tenant has a lease");
        }
        String code = InvitationCode.create();
        Instant expiresAt = Instant.now().plus(INVITATION_TTL);
        Invitation saved = invitationRepo.save(new Invitation(InvitationCode.hash(code), role, leaseId, actorEmail, expiresAt));
        recordAudit(actorEmail, "invitation.created", "invitation", saved.getId().toString(), role + unit);
        return new NewInvitation(code, role, leaseId, expiresAt);
    }

    @Transactional
    public AuthTokens register(String name, String email, String password, String code) {
        Invitation invitation = openInvitation(code);
        String cleanEmail = cleanEmail(email);
        if (userRepo.findByEmail(cleanEmail).isPresent()) {
            throw new IllegalStateException("Email already registered");
        }
        AppUser u = userRepo.save(newUser(cleanEmail, name.trim(), invitation.getRole(), invitation.getLeaseId(), password));
        invitation.use(u.getId());
        recordAudit(cleanEmail, "invitation.used", "user", cleanEmail, u.getRole());
        return issueTokens(u);
    }

    /** For a tenant who already has an account: a new lease, or an account of a release without invitations. */
    @Transactional
    public UserDto redeem(UUID userId, String code) {
        AppUser u = userRepo.findById(userId).orElseThrow(() -> new SecurityException("Account not found"));
        Invitation invitation = openInvitation(code);
        if (!"TENANT".equals(u.getRole()) || !"TENANT".equals(invitation.getRole())) {
            throw new IllegalArgumentException("This code is not for your account");
        }
        u.setLeaseId(invitation.getLeaseId());
        invitation.use(u.getId());
        recordAudit(u.getEmail(), "invitation.used", "user", u.getEmail(), "TENANT");
        return toDto(u);
    }

    private Invitation openInvitation(String code) {
        return invitationRepo.findByCodeHashForUpdate(InvitationCode.hash(code))
                .filter(Invitation::isOpen)
                .filter(i -> i.getLeaseId() == null || leaseRepo.findById(i.getLeaseId()).filter(UnitLease::isActive).isPresent())
                .orElseThrow(() -> new IllegalArgumentException("The invitation code is wrong, used or expired. Please ask for a new one"));
    }

    public AuthTokens login(String email, String password) {
        return userRepo.findByEmail(cleanEmail(email))
                .filter(this::maySignIn)
                .filter(u -> AuthCrypto.verifyPassword(password, u.getPasswordHash()))
                .map(this::issueTokens)
                .orElseThrow(() -> new SecurityException("Invalid email or password"));
    }

    public AuthTokens refresh(String refreshToken) {
        return userOf(refreshToken, "refresh")
                .map(this::issueTokens)
                .orElseThrow(() -> new SecurityException("Invalid or expired refresh token"));
    }

    /** Role and lease come from the database, so that a change counts at once. */
    public Optional<AuthPrincipal> parseAccessToken(String token) {
        return userOf(token, "access").map(u -> new AuthPrincipal(u.getId(), u.getEmail(), u.getRole(), u.getLeaseId()));
    }

    private Optional<AppUser> userOf(String token, String kind) {
        return AuthCrypto.verifyJwt(token, props.jwtSecret())
                .filter(c -> kind.equals(c.kind()))
                .flatMap(c -> userRepo.findById(UUID.fromString(c.sub())))
                .filter(this::maySignIn);
    }

    public UserDto me(UUID userId) {
        return userRepo.findById(userId).map(this::toDto).orElseThrow(() -> new SecurityException("Account not found"));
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
