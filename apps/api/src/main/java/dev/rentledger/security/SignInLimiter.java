package dev.rentledger.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Stops the guessing of passwords. It counts an attempt before the password is checked, so that many at once do not slip through,
 * and takes it back when the password was right. Do not call it inside a transaction: a refused sign-in would undo the count.
 * ponytail: no limit per account over all addresses. With one, anybody could lock the landlord out. A second factor would solve both.
 */
@Component
public class SignInLimiter {

    static final int PER_ACCOUNT = 10;
    static final int PER_ADDRESS = 50;
    private static final Logger log = LoggerFactory.getLogger(SignInLimiter.class);

    private record Count(int attempts, long secondsLeft) {}

    private final JdbcClient jdbc;

    public SignInLimiter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void attempt(String address, String email) {
        jdbc.sql("DELETE FROM sign_in_attempts WHERE key_hash IN (SELECT key_hash FROM sign_in_attempts WHERE window_ends < now() LIMIT 100 FOR UPDATE SKIP LOCKED)").update();
        String network = network(address);
        count(network, PER_ADDRESS, network);
        count(network + "|" + email, PER_ACCOUNT, network);
    }

    public void succeeded(String address, String email) {
        String network = network(address);
        jdbc.sql("DELETE FROM sign_in_attempts WHERE key_hash = ?").param(AuthCrypto.sha256(network + "|" + email)).update();
        jdbc.sql("UPDATE sign_in_attempts SET attempts = GREATEST(attempts - 1, 0) WHERE key_hash = ?").param(AuthCrypto.sha256(network)).update();
    }

    private void count(String key, int limit, String network) {
        Count now = jdbc.sql("""
                INSERT INTO sign_in_attempts AS a (key_hash, attempts, window_ends) VALUES (?, 1, now() + interval '15 minutes')
                ON CONFLICT (key_hash) DO UPDATE SET
                  attempts = CASE WHEN a.window_ends < now() THEN 1 ELSE a.attempts + 1 END,
                  window_ends = CASE WHEN a.window_ends < now() THEN excluded.window_ends ELSE a.window_ends END
                RETURNING attempts, CEIL(EXTRACT(EPOCH FROM window_ends - now()))::bigint""")
                .param(AuthCrypto.sha256(key)).query((rs, n) -> new Count(rs.getInt(1), rs.getLong(2))).single();
        if (now.attempts() <= limit) return;
        if (now.attempts() == limit + 1) log.warn("Sign-in from {} is blocked for {} seconds", network, now.secondsLeft());
        throw new TooManyAttemptsException(Math.max(1, now.secondsLeft()));
    }

    /** One IPv6 customer has at least 2^64 addresses. */
    static String network(String address) {
        try {
            InetAddress ip = InetAddress.getByName(address);
            return ip instanceof Inet6Address ? HexFormat.of().formatHex(Arrays.copyOf(ip.getAddress(), 8)) + "/64" : ip.getHostAddress();
        } catch (UnknownHostException e) {
            return address;
        }
    }
}
