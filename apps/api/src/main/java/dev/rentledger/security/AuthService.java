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
import org.springframework.jdbc.core.simple.JdbcClient;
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
    private static final String DEMO_LANDLORD = "landlord@rentledger.dev";
    private static final String DEMO_TENANT = "tenant@rentledger.dev";
    public static final Set<String> DEMO_EMAILS = Set.of(DEMO_LANDLORD, "accountant@rentledger.dev", DEMO_TENANT);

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
    private final OrganizationGuard guard;
    private final TransactionTemplate tx;
    private final JdbcClient jdbc;

    public AuthService(
            AppUserRepository userRepo,
            AuditLogRepository auditRepo,
            InvitationRepository invitationRepo,
            UnitLeaseRepository leaseRepo,
            RentLedgerProperties props,
            SessionStore sessions,
            SignInLimiter limiter,
            PasswordResets resets,
            OrganizationGuard guard,
            TransactionTemplate tx,
            JdbcClient jdbc
    ) {
        this.userRepo = userRepo;
        this.auditRepo = auditRepo;
        this.invitationRepo = invitationRepo;
        this.leaseRepo = leaseRepo;
        this.props = props;
        this.sessions = sessions;
        this.limiter = limiter;
        this.resets = resets;
        this.guard = guard;
        this.tx = tx;
        this.jdbc = jdbc;
    }

    /** Returns the organization of the demo. */
    @Transactional
    public UUID seedDemoUsers() {
        UUID organization = userRepo.findByEmail(DEMO_LANDLORD).map(AppUser::getOrganizationId).orElseGet(this::newOrganization);
        createUserIfMissing(DEMO_LANDLORD, "Building Landlord", "LANDLORD", organization, DEMO_PASSWORD);
        createUserIfMissing("accountant@rentledger.dev", "Finance Accountant", "ACCOUNTANT", organization, DEMO_PASSWORD);
        createUserIfMissing(DEMO_TENANT, "Vu Thi Mai Anh (P302)", "TENANT", organization, DEMO_PASSWORD);
        return organization;
    }

    private UUID newOrganization() {
        return jdbc.sql("INSERT INTO organizations (id) VALUES (gen_random_uuid()) RETURNING id").query(UUID.class).single();
    }

    /** The one landlord of this server, if there is only one. Somebody without a building counts too: the money may be theirs. */
    public Optional<UUID> onlyOrganization() {
        List<AppUser> all = userRepo.findByRole("LANDLORD");
        List<AppUser> working = all.stream().filter(this::maySignIn).toList();
        List<UUID> found = (working.isEmpty() ? all : working).stream().map(AppUser::getOrganizationId).distinct().toList();
        return found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty();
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

    /**
     * Every new address is a landlord with data of their own. Only if no landlord can sign in any more,
     * the new one takes over what is there: the data of a demo, or of the only landlord, would be lost otherwise.
     */
    @Transactional
    public boolean createLandlord(String rawEmail, String password) {
        String email = cleanEmail(rawEmail);
        if (DEMO_EMAILS.contains(email)) {
            throw new IllegalStateException("RENTLEDGER_ADMIN_EMAIL is the address of a demo account. Please use another one");
        }
        Optional<AppUser> known = userRepo.findByEmail(email);
        if (known.isPresent()) {
            if ("LANDLORD".equals(known.get().getRole())) return false;
            throw new IllegalStateException("RENTLEDGER_ADMIN_EMAIL is the address of a tenant or accountant here. Please use another one");
        }
        if (password == null || password.length() < MIN_ADMIN_PASSWORD || DEMO_PASSWORD.equals(password)) {
            throw new IllegalStateException("RENTLEDGER_ADMIN_PASSWORD must have at least " + MIN_ADMIN_PASSWORD + " characters");
        }
        return createUserIfMissing(email, "Landlord", "LANDLORD", hasLandlord() ? newOrganization() : takeOver(), password);
    }

    private UUID takeOver() {
        Optional<UUID> oldest = jdbc.sql("SELECT id FROM organizations ORDER BY created_at, id LIMIT 1").query(UUID.class).optional();
        if (oldest.isEmpty()) return newOrganization();
        List<AppUser> people = userRepo.findByOrganizationIdOrderByCreatedAtAsc(oldest.get());
        if (people.stream().anyMatch(u -> DEMO_LANDLORD.equals(u.getEmail()))) {
            // In a demo everybody could invite themselves. The new landlord lets in whom they know
            AuthPrincipal system = AuthPrincipal.system(oldest.get());
            people.stream().filter(u -> !u.isClosed() && !DEMO_EMAILS.contains(u.getEmail())).forEach(u -> {
                close(u);
                recordAudit(system, "account.closed", "user", u.getEmail(), "Open since the demo");
            });
            jdbc.sql("UPDATE invitations SET expires_at = now() WHERE organization_id = ? AND used_at IS NULL AND expires_at > now()").param(oldest.get()).update();
            // Its key signs transfers, and anybody could have made it and kept it
            jdbc.sql("DELETE FROM sepay_connections WHERE organization_id = ? RETURNING id").param(oldest.get()).query(UUID.class).optional()
                    .ifPresent(id -> recordAudit(system, "sepay.disconnected", "sepay_connection", id.toString(), "Open since the demo"));
        }
        return oldest.get();
    }

    private void close(AppUser u) {
        u.setClosedAt(Instant.now());
        sessions.endAll(u.getId());
        resets.forget(u.getId());
    }

    private boolean createUserIfMissing(String email, String name, String role, UUID organizationId, String password) {
        if (userRepo.findByEmail(email).isPresent()) return false;
        userRepo.save(newUser(email, name, role, null, organizationId, password));
        return true;
    }

    private static AppUser newUser(String email, String name, String role, UUID leaseId, UUID organizationId, String password) {
        AppUser u = new AppUser();
        u.setOrganizationId(organizationId);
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
    public NewInvitation invite(String role, UUID leaseId, AuthPrincipal actor) {
        String unit = "";
        if ("TENANT".equals(role)) {
            if (leaseId == null) throw new IllegalArgumentException("leaseId is required to invite a tenant");
            guard.lease(actor, leaseId);
            UnitLease lease = leaseRepo.findById(leaseId).orElseThrow();
            if (!lease.isActive()) throw new IllegalStateException("Lease " + lease.getUnitCode() + " is already settled");
            unit = " for " + lease.getUnitCode();
        } else if (leaseId != null) {
            throw new IllegalArgumentException("Only a tenant has a lease");
        }
        String code = InvitationCode.create();
        Instant expiresAt = Instant.now().plus(INVITATION_TTL);
        Invitation saved = invitationRepo.save(new Invitation(InvitationCode.hash(code), role, leaseId, actor.organizationId(), actor.email(), expiresAt));
        recordAudit(actor, "invitation.created", "invitation", saved.getId().toString(), role + unit);
        return new NewInvitation(code, role, leaseId, expiresAt);
    }

    @Transactional
    public AuthTokens register(String name, String email, String password, String code) {
        Invitation invitation = openInvitation(code);
        String cleanEmail = cleanEmail(email);
        if (userRepo.findByEmail(cleanEmail).isPresent()) {
            throw new IllegalStateException("Email already registered");
        }
        AppUser u = userRepo.saveAndFlush(newUser(cleanEmail, name.trim(), invitation.getRole(), invitation.getLeaseId(), invitation.getOrganizationId(), password));
        invitation.use(u.getId());
        recordAudit(u, "invitation.used", "user", cleanEmail, u.getRole());
        return tokens(u, sessions.open(u.getId()));
    }

    /** For a tenant who already has an account: a new lease, or an account of a release without invitations. */
    @Transactional
    public UserDto redeem(AuthPrincipal actor, String code) {
        AppUser u = userRepo.findByIdForUpdate(actor.userId()).orElseThrow(() -> new SecurityException("Account not found"));
        Invitation invitation = openInvitation(code);
        if (!"TENANT".equals(u.getRole()) || !"TENANT".equals(invitation.getRole())) {
            throw new IllegalArgumentException("This code is not for your account");
        }
        if (!u.getOrganizationId().equals(invitation.getOrganizationId())) {
            // The landlord of before may have made a code for this account, and used it
            resets.forget(u.getId());
            sessions.endOthers(u.getId(), actor.sessionId());
            recordAudit(u, "account.moved", "user", u.getEmail(), "Took an invitation of another landlord");
            u.setOrganizationId(invitation.getOrganizationId());
        }
        u.setLeaseId(invitation.getLeaseId());
        invitation.use(u.getId());
        recordAudit(u, "invitation.used", "user", u.getEmail(), "TENANT");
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
                recordAudit(u, "session.token_reused", "user", u.getEmail(), "An old refresh token came back. The session has ended");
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
        recordAudit(u, "session.all_ended", "user", u.getEmail(), "");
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
            recordAudit(u, "password.changed", "user", u.getEmail(), "");
            return tokens(u, sessions.open(userId));
        });
        limiter.succeeded(address, found.getEmail());
        return tokens;
    }

    /** Checked under the lock, because a tenant can move to another landlord. */
    private AppUser lockAccount(UUID userId, AuthPrincipal actor) {
        return userRepo.findByIdForUpdate(userId).filter(u -> u.getOrganizationId().equals(actor.organizationId()))
                .orElseThrow(() -> new OrganizationGuard.NotFoundException("Account"));
    }

    /** The landlord hands the code over. There is no mail server, and they know the person. */
    @Transactional
    public PasswordResets.ResetCode createResetCode(UUID userId, AuthPrincipal actor) {
        AppUser u = lockAccount(userId, actor);
        // Otherwise an open window of a landlord, or the public password of the demo landlord, would be enough to take one over
        if ("LANDLORD".equals(u.getRole())) {
            throw new IllegalStateException("The password of a landlord is reset on the server, with RESET_CODE_FOR in .env");
        }
        refuseDemoAccount(u);
        if (u.isClosed()) throw new IllegalStateException(u.getEmail() + " is closed. Let them in again first");
        return newResetCode(u, actor);
    }

    /** For a landlord who forgot the password: whoever can restart the server and read its log may have a code. */
    @Transactional
    public Optional<PasswordResets.ResetCode> createResetCodeAtStart(String email) {
        return userRepo.findByEmail(cleanEmail(email)).flatMap(u -> userRepo.findByIdForUpdate(u.getId()))
                .filter(u -> !u.isClosed() && !DEMO_EMAILS.contains(u.getEmail()))
                .map(u -> newResetCode(u, AuthPrincipal.system(u.getOrganizationId())));
    }

    private PasswordResets.ResetCode newResetCode(AppUser u, AuthPrincipal actor) {
        recordAudit(actor, "password.reset_code_created", "user", u.getEmail(), u.getRole());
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
            recordAudit(u, "password.reset", "user", u.getEmail(), "");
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

    public List<Account> accounts(UUID organizationId) {
        List<AppUser> users = userRepo.findByOrganizationIdOrderByCreatedAtAsc(organizationId);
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
        AppUser u = lockAccount(userId, actor);
        if (u.getId().equals(actor.userId())) throw new IllegalStateException("You cannot close your own account");
        refuseDemoAccount(u);
        if (open) u.setClosedAt(null);
        else close(u);
        recordAudit(actor, open ? "account.reopened" : "account.closed", "user", u.getEmail(), u.getRole());
        return account(u, toDto(u).unitCode());
    }

    /** Role and lease come from the database, so that a change counts at once. */
    public Optional<AuthPrincipal> parseAccessToken(String token) {
        return AuthCrypto.verifyJwt(token, props.jwtSecret())
                .flatMap(c -> sessions.userOf(c.sid())
                        .flatMap(userRepo::findById)
                        .filter(this::maySignIn)
                        .map(u -> new AuthPrincipal(u.getId(), u.getEmail(), u.getRole(), u.getLeaseId(), u.getOrganizationId(), c.sid())));
    }

    public UserDto me(UUID userId) {
        return userRepo.findById(userId).map(this::toDto).orElseThrow(() -> new SecurityException("Account not found"));
    }

    public void recordAudit(AuthPrincipal actor, String action, String resourceType, String resourceId, String detail) {
        recordAudit(actor.organizationId(), actor.email(), action, resourceType, resourceId, detail);
    }

    private void recordAudit(AppUser actor, String action, String resourceType, String resourceId, String detail) {
        recordAudit(actor.getOrganizationId(), actor.getEmail(), action, resourceType, resourceId, detail);
    }

    private void recordAudit(UUID organizationId, String actorEmail, String action, String resourceType, String resourceId, String detail) {
        AuditLog log = new AuditLog();
        log.setOrganizationId(organizationId);
        log.setActorEmail(actorEmail);
        log.setAction(action);
        log.setResourceType(resourceType);
        log.setResourceId(resourceId);
        log.setDetail(detail != null ? detail : "");
        auditRepo.save(log);
    }

    public List<AuditLog> recentAuditLogs(UUID organizationId) {
        return auditRepo.findTop50ByOrganizationIdOrderByCreatedAtDesc(organizationId);
    }
}
