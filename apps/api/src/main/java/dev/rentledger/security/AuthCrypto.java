package dev.rentledger.security;

import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;

/**
 * Zero-dependency FinTech Auth & RBAC cryptographic primitives:
 * - PBKDF2WithHmacSHA256 password hashing with 16-byte random salt & constant-time verify
 * - Standard HS256 JWT signing & verification
 * - 3-tier RBAC hierarchy: TENANT (1) < ACCOUNTANT (2) < LANDLORD (3)
 */
public final class AuthCrypto {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Base64.Encoder B64_URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_URL_DEC = Base64.getUrlDecoder();
    private static final int PBKDF2_ITERATIONS = 65_536;
    private static final int PBKDF2_KEY_BITS = 256;

    private static final Map<String, Integer> ROLE_LEVELS = Map.of(
            "TENANT", 1,
            "ACCOUNTANT", 2,
            "LANDLORD", 3
    );

    public record JwtClaims(
            String sub,
            String email,
            String name,
            String role,
            String unitCode,
            String kind,
            long iat,
            long exp
    ) {}

    private AuthCrypto() {}

    public static boolean hasRole(String userRole, String requiredRole) {
        if (userRole == null || requiredRole == null) return false;
        int u = ROLE_LEVELS.getOrDefault(userRole.toUpperCase(), 0);
        int req = ROLE_LEVELS.getOrDefault(requiredRole.toUpperCase(), 99);
        return u >= req;
    }

    public static String hashPassword(String rawPassword) {
        try {
            byte[] salt = new byte[16];
            RANDOM.nextBytes(salt);
            PBEKeySpec spec = new PBEKeySpec(rawPassword.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS);
            byte[] derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return "pbkdf2$" + HexFormat.of().formatHex(salt) + "$" + HexFormat.of().formatHex(derived);
        } catch (Exception e) {
            throw new IllegalStateException("Password hashing failed", e);
        }
    }

    public static boolean verifyPassword(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null) return false;
        String[] parts = storedHash.split("\\$");
        if (parts.length != 3 || !"pbkdf2".equals(parts[0])) return false;
        try {
            byte[] salt = HexFormat.of().parseHex(parts[1]);
            byte[] expected = HexFormat.of().parseHex(parts[2]);
            PBEKeySpec spec = new PBEKeySpec(rawPassword.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS);
            byte[] actual = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return MessageDigest.isEqual(actual, expected);
        } catch (Exception e) {
            return false;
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

    public static String signJwt(
            String sub,
            String email,
            String name,
            String role,
            String unitCode,
            String kind,
            long ttlSeconds,
            String secret
    ) {
        try {
            long now = Instant.now().getEpochSecond();
            JwtClaims claims = new JwtClaims(sub, email, name, role, unitCode, kind, now, now + ttlSeconds);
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
            if (claims.exp() < Instant.now().getEpochSecond()) {
                return Optional.empty();
            }
            return Optional.of(claims);
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
