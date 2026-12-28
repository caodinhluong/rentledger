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
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class AuthService {

    private static final long ACCESS_TTL_SEC = 3600L;
    private static final Duration INVITATION_TTL = Duration.ofDays(7);
    private static final int MIN_ADMIN_PASSWORD = 12;
    /** Checking an unknown address takes as long as checking a known one. */
    private static final String NOBODY = AuthCrypto.hashPassword(UUID.randomUUID().toString());

    private static final String DEMO_PASSWORD = "rentledger123";
    private static final String DEMO_TENANT = "tenant@rentledger.dev";
    private static final Set<String> DEMO_EMAILS = Set.of("landlord@rentledger.dev", "accountant@rentledger.dev", DEMO_TENANT);

    public record UserDto(UUID id, String email, String name, String role, UUID leaseId, String unitCode) {}
    public record AuthTokens(String accessToken, String refreshToken, UserDto user) {}
    public record Account(UUID id, String email, String name, String role, String unitCode, boolean open, boolean demo, Instant createdAt) {}
    public record NewInvitation(String code, String role, UUID leaseId, Instant expiresAt) {}

    private final AppUserRepository userRepo;
    private final AuditLogRepository auditRepo;
    private final InvitationRepository invitationRepo;
    private final UnitLeaseRepository leaseRepo;
    private final RentLedgerProperties props;
    private final SessionStore sessions;
    private final SignInLimiter limiter;
    private final PasswordResets resets;
    private final TransactionTemplate tx;

    public AuthService(
            AppUserRepository userRepo,
            AuditLogRepository auditRepo,
            InvitationRepository invitationRepo,
            UnitLeaseRepository leaseRepo,
            RentLedgerProperties props,
            SessionStore sessions,
            SignInLimiter limiter,
            PasswordResets resets,
            TransactionTemplate tx
    ) {
        this.userRepo = userRepo;
        this.auditRepo = auditRepo;
        this.invitationRepo = invitationRepo;
        this.leaseRepo = leaseRepo;
        this.props = props;
        this.sessions = sessions;
        this.limiter = limiter;
        this.resets = resets;
        this.tx = tx;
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
        return !u.isClosed() && (props.isDemo() || !DEMO_EMAILS.contains(u.getEmail()));
    }

    private AuthTokens tokens(AppUser u, SessionStore.Session session) {
        return new AuthTokens(AuthCrypto.signJwt(u.getId(), session.id(), ACCESS_TTL_SEC, props.jwtSecret()), session.refreshToken(), toDto(u));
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
        AppUser u = userRepo.saveAndFlush(newUser(cleanEmail, name.trim(), invitation.getRole(), invitation.getLeaseId(), password));
        invitation.use(u.getId());
        recordAudit(cleanEmail, "invitation.used", "user", cleanEmail, u.getRole());
        return tokens(u, sessions.open(u.getId()));
    }

    /** For a tenant who already has an account: a new lease, or an account of a release without invitations. */
    @Transactional
    public UserDto redeem(UUID userId, String code) {
        AppUser u = userRepo.findByIdForUpdate(userId).orElseThrow(() -> new SecurityException("Account not found"));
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

    public AuthTokens login(String rawEmail, String password, String address) {
        String email = cleanEmail(rawEmail);
        limiter.attempt(address, email);
        AppUser found = userRepo.findByEmail(email).filter(this::maySignIn).orElse(null);
        if (!AuthCrypto.verifyPassword(password, found == null ? NOBODY : found.getPasswordHash())) throw wrongPassword();
        AuthTokens tokens = tx.execute(s -> {
            AppUser u = lockUnchanged(found, password).filter(this::maySignIn).orElseThrow(AuthService::wrongPassword);
            if (AuthCrypto.isOutdated(u.getPasswordHash())) u.setPasswordHash(AuthCrypto.hashPassword(password));
            return tokens(u, sessions.open(u.getId()));
        });
        limiter.succeeded(address, email);
        return tokens;
    }

    /** Checking a password is slow, so it happens before the lock, and again only if the password changed in between. */
    private Optional<AppUser> lockUnchanged(AppUser checked, String password) {
        return userRepo.findByIdForUpdate(checked.getId())
                .filter(u -> u.getPasswordHash().equals(checked.getPasswordHash()) || AuthCrypto.verifyPassword(password, u.getPasswordHash()));
    }

    private static SecurityException wrongPassword() {
        return new SecurityException("Invalid email or password");
    }

    public AuthTokens refresh(String refreshToken) {
        return tx.execute(s -> sessions.renew(refreshToken).flatMap(session -> {
            AppUser u = userRepo.findById(session.userId()).orElseThrow();
            if (session.refreshToken() == null) {
                recordAudit(u.getEmail(), "session.token_reused", "user", u.getEmail(), "An old refresh token came back. The session has ended");
                return Optional.empty();
            }
            return Optional.of(u).filter(this::maySignIn).map(user -> tokens(user, session));
        })).orElseThrow(() -> new SecurityException("The session has ended. Please sign in again"));
    }

    public void logout(String refreshToken) {
        sessions.endOf(refreshToken);
    }

    @Transactional
    public void logoutEverywhere(UUID userId) {
        AppUser u = userRepo.findByIdForUpdate(userId).orElseThrow();
        sessions.endAll(userId);
        recordAudit(u.getEmail(), "session.all_ended", "user", u.getEmail(), "");
    }

    /** Ends every session, and starts a new one for whoever knew the password. */
    public AuthTokens changePassword(UUID userId, String current, String next, String address) {
        AppUser found = userRepo.findById(userId).orElseThrow();
        refuseDemoAccount(found);
        limiter.attempt(address, found.getEmail());
        if (!AuthCrypto.verifyPassword(current, found.getPasswordHash())) throw new IllegalArgumentException("The current password is wrong");
        String hash = AuthCrypto.hashPassword(next);
        AuthTokens tokens = tx.execute(s -> {
            AppUser u = lockUnchanged(found, current).filter(this::maySignIn)
                    .orElseThrow(() -> new IllegalArgumentException("The current password is wrong"));
            u.setPasswordHash(hash);
            sessions.endAll(userId);
            resets.forget(userId);
            recordAudit(u.getEmail(), "password.changed", "user", u.getEmail(), "");
            return tokens(u, sessions.open(userId));
        });
        limiter.succeeded(address, found.getEmail());
        return tokens;
    }

    /** The landlord hands the code over. There is no mail server, and they know the person. */
    @Transactional
    public PasswordResets.ResetCode createResetCode(UUID userId, AuthPrincipal actor) {
        AppUser u = userRepo.findByIdForUpdate(userId).orElseThrow(() -> new IllegalArgumentException("Account not found"));
        // Otherwise an open window of a landlord, or the public password of the demo landlord, would be enough to take one over
        if ("LANDLORD".equals(u.getRole())) {
            throw new IllegalStateException("The password of a landlord is reset on the server, with RESET_CODE_FOR in .env");
        }
        refuseDemoAccount(u);
        if (u.isClosed()) throw new IllegalStateException(u.getEmail() + " is closed. Let them in again first");
        return newResetCode(u, actor.email());
    }

    /** For a landlord who forgot the password: whoever can restart the server and read its log may have a code. */
    @Transactional
    public Optional<PasswordResets.ResetCode> createResetCodeAtStart(String email) {
        return userRepo.findByEmail(cleanEmail(email)).flatMap(u -> userRepo.findByIdForUpdate(u.getId()))
                .filter(u -> !u.isClosed() && !DEMO_EMAILS.contains(u.getEmail()))
                .map(u -> newResetCode(u, "system"));
    }

    private PasswordResets.ResetCode newResetCode(AppUser u, String actorEmail) {
        recordAudit(actorEmail, "password.reset_code_created", "user", u.getEmail(), u.getRole());
        return resets.create(u.getId(), u.getEmail());
    }

    /** Ends every session, like a change of the password. 80 random bits need no limit against guessing. */
    public AuthTokens resetPassword(String code, String next, String address) {
        UUID userId = resets.userOf(code).orElseThrow(AuthService::wrongResetCode);
        String hash = AuthCrypto.hashPassword(next);
        AuthTokens tokens = tx.execute(s -> {
            AppUser u = userRepo.findByIdForUpdate(userId).filter(this::maySignIn).filter(x -> resets.use(userId, code))
                    .orElseThrow(AuthService::wrongResetCode);
            u.setPasswordHash(hash);
            sessions.endAll(userId);
            recordAudit(u.getEmail(), "password.reset", "user", u.getEmail(), "");
            return tokens(u, sessions.open(userId));
        });
        // They probably tried a few times before they asked
        limiter.succeeded(address, tokens.user().email());
        return tokens;
    }

    private static IllegalArgumentException wrongResetCode() {
        return new IllegalArgumentException("The reset code is wrong, used or expired. Please ask for a new one");
    }

    private static void refuseDemoAccount(AppUser u) {
        if (DEMO_EMAILS.contains(u.getEmail())) throw new IllegalStateException("Demo accounts stay as they are");
    }

    public List<Account> accounts() {
        List<AppUser> users = userRepo.findAllByOrderByCreatedAtAsc();
        Map<UUID, String> units = leaseRepo.findAllById(users.stream().map(AppUser::getLeaseId).filter(Objects::nonNull).toList())
                .stream().collect(Collectors.toMap(UnitLease::getId, UnitLease::getUnitCode));
        return users.stream().map(u -> account(u, units.get(u.getLeaseId()))).toList();
    }

    private Account account(AppUser u, String unitCode) {
        return new Account(u.getId(), u.getEmail(), u.getName(), u.getRole(), unitCode, maySignIn(u), DEMO_EMAILS.contains(u.getEmail()), u.getCreatedAt());
    }

    /** Somebody who left. It counts at once, whatever tokens they still have. */
    @Transactional
    public Account setAccess(UUID userId, boolean open, AuthPrincipal actor) {
        AppUser u = userRepo.findByIdForUpdate(userId).orElseThrow(() -> new IllegalArgumentException("Account not found"));
        if (u.getId().equals(actor.userId())) throw new IllegalStateException("You cannot close your own account");
        refuseDemoAccount(u);
        u.setClosedAt(open ? null : Instant.now());
        if (!open) {
            sessions.endAll(userId);
            resets.forget(userId);
        }
        recordAudit(actor.email(), open ? "account.reopened" : "account.closed", "user", u.getEmail(), u.getRole());
        return account(u, toDto(u).unitCode());
    }

    /** Role and lease come from the database, so that a change counts at once. */
    public Optional<AuthPrincipal> parseAccessToken(String token) {
        return AuthCrypto.verifyJwt(token, props.jwtSecret())
                .flatMap(c -> sessions.userOf(c.sid()))
                .flatMap(userRepo::findById)
                .filter(this::maySignIn)
                .map(u -> new AuthPrincipal(u.getId(), u.getEmail(), u.getRole(), u.getLeaseId()));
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
