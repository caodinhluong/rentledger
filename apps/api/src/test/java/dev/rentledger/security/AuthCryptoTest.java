package dev.rentledger.security;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

class AuthCryptoTest {

    @Test
    void hashesAndVerifiesPasswordsWithUniquePbkdf2Salt() {
        String h1 = AuthCrypto.hashPassword("rentledger123");
        String h2 = AuthCrypto.hashPassword("rentledger123");

        assertThat(h1).isNotEqualTo(h2);
        assertThat(AuthCrypto.verifyPassword("rentledger123", h1)).isTrue();
        assertThat(AuthCrypto.verifyPassword("wrong", h1)).isFalse();
        assertThat(AuthCrypto.verifyPassword("rentledger123", "invalid")).isFalse();
    }

    @Test
    void stillKnowsPasswordsOfEarlierReleasesAndMarksThem() {
        String earlier = "pbkdf2$000102030405060708090a0b0c0d0e0f$e20f5b0bff82c37675e023924d7997bcfbbf502629695e573cb2f27a05030bd0";
        assertThat(AuthCrypto.verifyPassword("a long password", earlier)).isTrue();
        assertThat(AuthCrypto.verifyPassword("a long passwore", earlier)).isFalse();
        assertThat(AuthCrypto.isOutdated(earlier)).isTrue();
        String now = AuthCrypto.hashPassword("a long password");
        assertThat(fastestRefusal(earlier)).as("a refusal does not tell how old the hash is").isGreaterThan(fastestRefusal(now) / 2);
        assertThat(AuthCrypto.isOutdated(AuthCrypto.hashPassword("a long password"))).isFalse();
    }

    private static long fastestRefusal(String hash) {
        return LongStream.range(0, 3).map(i -> {
            long start = System.nanoTime();
            AuthCrypto.verifyPassword("a wrong password", hash);
            return System.nanoTime() - start;
        }).min().orElseThrow();
    }

    @Test
    void signsVerifiesAndRejectsTamperedExpiredOrSessionlessJwt() {
        String secret = "unit-test-secret";
        UUID user = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        String token = AuthCrypto.signJwt(user, session, 120, secret);

        var claims = AuthCrypto.verifyJwt(token, secret);
        assertThat(claims).isPresent();
        assertThat(claims.get().sub()).isEqualTo(user.toString());
        assertThat(claims.get().sid()).isEqualTo(session);

        assertThat(AuthCrypto.verifyJwt(token, "wrong-secret")).isEmpty();
        assertThat(AuthCrypto.verifyJwt(token + "x", secret)).isEmpty();
        assertThat(AuthCrypto.verifyJwt(AuthCrypto.signJwt(user, session, -5, secret), secret)).isEmpty();
        assertThat(AuthCrypto.verifyJwt(AuthCrypto.signJwt(user, null, 120, secret), secret)).isEmpty();
    }

    @Test
    void enforcesThreeTierRbacHierarchy() {
        assertThat(AuthCrypto.hasRole("LANDLORD", "LANDLORD")).isTrue();
        assertThat(AuthCrypto.hasRole("LANDLORD", "ACCOUNTANT")).isTrue();
        assertThat(AuthCrypto.hasRole("ACCOUNTANT", "ACCOUNTANT")).isTrue();
        assertThat(AuthCrypto.hasRole("ACCOUNTANT", "LANDLORD")).isFalse();
        assertThat(AuthCrypto.hasRole("TENANT", "ACCOUNTANT")).isFalse();
        assertThat(AuthCrypto.hasRole("TENANT", "TENANT")).isTrue();
    }
}
