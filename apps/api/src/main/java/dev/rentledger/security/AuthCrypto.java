package dev.rentledger.security;

import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;

/**
 * Zero-dependency FinTech Auth & RBAC cryptographic primitives:
 * - PBKDF2WithHmacSHA256 password hashing with 16-byte random salt & constant-time verify. The hash names its iterations
 * - Standard HS256 JWT signing & verification
 * - 3-tier RBAC hierarchy: TENANT (1) < ACCOUNTANT (2) < LANDLORD (3)
 */
public final class AuthCrypto {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Base64.Encoder B64_URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_URL_DEC = Base64.getUrlDecoder();
    /** What OWASP recommends for SHA-256. After raising it, passwords move over when their owners sign in. */
    private static final int PBKDF2_ITERATIONS = 600_000;
    /** Of hashes that do not name their iterations. */
    private static final int LEGACY_ITERATIONS = 65_536;
    private static final int PBKDF2_KEY_BITS = 256;

    private static final Map<String, Integer> ROLE_LEVELS = Map.of(
            "TENANT", 1,
            "ACCOUNTANT", 2,
            "LANDLORD", 3
    );

    /** Who it is and what they may do comes from the session, not from here. */
    public record JwtClaims(String sub, UUID sid, long iat, long exp) {}

    private AuthCrypto() {}

    public static boolean hasRole(String userRole, String requiredRole) {
        if (userRole == null || requiredRole == null) return false;
        int u = ROLE_LEVELS.getOrDefault(userRole.toUpperCase(), 0);
        int req = ROLE_LEVELS.getOrDefault(requiredRole.toUpperCase(), 99);
        return u >= req;
    }

    public static String hashPassword(String rawPassword) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return "pbkdf2$" + PBKDF2_ITERATIONS + "$" + HexFormat.of().formatHex(salt) + "$" + HexFormat.of().formatHex(derive(rawPassword, salt, PBKDF2_ITERATIONS));
    }

    public static boolean verifyPassword(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null) return false;
        String[] parts = storedHash.split("\\$");
        if (parts.length < 3 || parts.length > 4 || !"pbkdf2".equals(parts[0])) return false;
        try {
            int iterations = parts.length == 4 ? Integer.parseInt(parts[1]) : LEGACY_ITERATIONS;
            byte[] salt = HexFormat.of().parseHex(parts[parts.length - 2]);
            byte[] expected = HexFormat.of().parseHex(parts[parts.length - 1]);
            boolean right = MessageDigest.isEqual(derive(rawPassword, salt, iterations), expected);
            // Otherwise a quick answer would tell that there is an account, and that it is an old one
            if (!right && iterations < PBKDF2_ITERATIONS) derive(rawPassword, salt, PBKDF2_ITERATIONS - iterations);
            return right;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static boolean isOutdated(String storedHash) {
        return !storedHash.startsWith("pbkdf2$" + PBKDF2_ITERATIONS + "$");
    }

    private static byte[] derive(String rawPassword, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(rawPassword.toCharArray(), salt, iterations, PBKDF2_KEY_BITS);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Password hashing failed", e);
        }
    }

    /** For values that are random or only looked up. Never for passwords. */
    public static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] hmacSha256(String data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("JWT HMAC failed", e);
        }
    }

    public static String signJwt(UUID userId, UUID sessionId, long ttlSeconds, String secret) {
        try {
            long now = Instant.now().getEpochSecond();
            JwtClaims claims = new JwtClaims(userId.toString(), sessionId, now, now + ttlSeconds);
            String headerB64 = B64_URL_ENC.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
            String payloadB64 = B64_URL_ENC.encodeToString(MAPPER.writeValueAsBytes(claims));
            String signingInput = headerB64 + "." + payloadB64;
            String sigB64 = B64_URL_ENC.encodeToString(hmacSha256(signingInput, secret));
            return signingInput + "." + sigB64;
        } catch (Exception e) {
            throw new IllegalStateException("JWT signing failed", e);
        }
    }

    public static Optional<JwtClaims> verifyJwt(String token, String secret) {
        if (token == null || token.isBlank() || secret == null || secret.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) return Optional.empty();
        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = hmacSha256(signingInput, secret);
            byte[] actualSig = B64_URL_DEC.decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                return Optional.empty();
            }
            JwtClaims claims = MAPPER.readValue(B64_URL_DEC.decode(parts[1]), JwtClaims.class);
            if (claims.sid() == null || claims.exp() < Instant.now().getEpochSecond()) {
                return Optional.empty();
            }
            return Optional.of(claims);
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
