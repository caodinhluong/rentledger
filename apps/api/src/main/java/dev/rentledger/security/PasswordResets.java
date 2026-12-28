package dev.rentledger.security;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Codes for people who forgot their password. Lock the account first, so that closing it and using a code do not cross. */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class PasswordResets {

    private static final Duration TTL = Duration.ofHours(24);

    public record ResetCode(String code, String email, Instant expiresAt) {}

    private final JdbcClient jdbc;

    public PasswordResets(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The code is shown once. The database only knows its hash. */
    public ResetCode create(UUID userId, String email) {
        String code = InvitationCode.create();
        Instant expiresAt = Instant.now().plus(TTL);
        jdbc.sql("""
                INSERT INTO password_resets (user_id, code_hash, expires_at) VALUES (?, ?, ?)
                ON CONFLICT (user_id) DO UPDATE SET code_hash = excluded.code_hash, expires_at = excluded.expires_at""")
                .params(userId, InvitationCode.hash(code), OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC)).update();
        return new ResetCode(code, email, expiresAt);
    }

    @Transactional(propagation = Propagation.SUPPORTS)
    public Optional<UUID> userOf(String code) {
        return jdbc.sql("SELECT user_id FROM password_resets WHERE code_hash = ? AND expires_at > now()")
                .param(InvitationCode.hash(code)).query(UUID.class).optional();
    }

    public boolean use(UUID userId, String code) {
        return jdbc.sql("DELETE FROM password_resets WHERE user_id = ? AND code_hash = ? AND expires_at > now()")
                .params(userId, InvitationCode.hash(code)).update() == 1;
    }

    public void forget(UUID userId) {
        jdbc.sql("DELETE FROM password_resets WHERE user_id = ?").param(userId).update();
    }
}
