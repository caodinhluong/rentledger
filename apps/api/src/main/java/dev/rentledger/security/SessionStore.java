package dev.rentledger.security;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/** Sessions that end when somebody says so. A session that is over has no row any more. */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class SessionStore {

    /** `refreshToken` is null when an old token came back: somebody has a copy, and the session is over for both. */
    public record Session(UUID id, UUID userId, String refreshToken) {}

    private static final SecureRandom RANDOM = new SecureRandom();
    /** Two tabs may use the same token, and an answer may get lost on its way. */
    private static final int REUSE_SECONDS = 30;
    /** A week without use, and a month in any case. */
    private static final String EXPIRY = "LEAST(now() + interval '7 days', %s + interval '30 days')";

    private final JdbcClient jdbc;

    public SessionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Session open(UUID userId) {
        jdbc.sql("DELETE FROM user_sessions WHERE user_id = ? AND expires_at < now()").param(userId).update();
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO user_sessions (id, user_id, expires_at) VALUES (?, ?, " + EXPIRY.formatted("now()") + ")")
                .params(id, userId).update();
        return new Session(id, userId, newToken(id));
    }

    @Transactional(propagation = Propagation.SUPPORTS)
    public Optional<UUID> userOf(UUID sessionId) {
        return jdbc.sql("SELECT user_id FROM user_sessions WHERE id = ? AND expires_at > now()").param(sessionId).query(UUID.class).optional();
    }

    public Optional<Session> renew(String refreshToken) {
        String hash = AuthCrypto.sha256(refreshToken);
        Optional<Session> found = jdbc.sql("""
                SELECT id, user_id FROM user_sessions
                WHERE id = (SELECT session_id FROM refresh_tokens WHERE token_hash = ?) AND expires_at > now() FOR UPDATE""")
                .param(hash).query((rs, n) -> new Session(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), null)).optional();
        if (found.isEmpty()) return found;

        Session session = found.get();
        boolean replayed = jdbc.sql("SELECT COALESCE(used_at < now() - make_interval(secs => ?), false) FROM refresh_tokens WHERE token_hash = ?")
                .params(REUSE_SECONDS, hash).query(Boolean.class).single();
        if (replayed) {
            end(session.id());
            return found;
        }
        jdbc.sql("UPDATE refresh_tokens SET used_at = COALESCE(used_at, now()) WHERE token_hash = ?").param(hash).update();
        jdbc.sql("UPDATE user_sessions SET expires_at = " + EXPIRY.formatted("created_at") + " WHERE id = ?").param(session.id()).update();
        return Optional.of(new Session(session.id(), session.userId(), newToken(session.id())));
    }

    @Transactional
    public void endOf(String refreshToken) {
        jdbc.sql("DELETE FROM user_sessions WHERE id = (SELECT session_id FROM refresh_tokens WHERE token_hash = ?)")
                .param(AuthCrypto.sha256(refreshToken)).update();
    }

    public void endAll(UUID userId) {
        jdbc.sql("DELETE FROM user_sessions WHERE user_id = ?").param(userId).update();
    }

    public void endOthers(UUID userId, UUID keep) {
        jdbc.sql("DELETE FROM user_sessions WHERE user_id = ? AND id <> ?").params(userId, keep).update();
    }

    private void end(UUID id) {
        jdbc.sql("DELETE FROM user_sessions WHERE id = ?").param(id).update();
    }

    private String newToken(UUID sessionId) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.sql("INSERT INTO refresh_tokens (token_hash, session_id) VALUES (?, ?)").params(AuthCrypto.sha256(token), sessionId).update();
        return token;
    }
}
