package dev.rentledger.security;

import org.junit.jupiter.api.Test;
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
    void signsVerifiesAndRejectsTamperedOrExpiredJwt() {
        String secret = "unit-test-secret";
        String token = AuthCrypto.signJwt(
                "00000000-0000-0000-0000-000000000001",
                "landlord@rentledger.dev",
                "Landlord",
                "LANDLORD",
                null,
                "access",
                120,
                secret
        );

        var claims = AuthCrypto.verifyJwt(token, secret);
        assertThat(claims).isPresent();
        assertThat(claims.get().email()).isEqualTo("landlord@rentledger.dev");
        assertThat(claims.get().role()).isEqualTo("LANDLORD");

        assertThat(AuthCrypto.verifyJwt(token, "wrong-secret")).isEmpty();
        assertThat(AuthCrypto.verifyJwt(token + "x", secret)).isEmpty();

        String expired = AuthCrypto.signJwt(
                "00000000-0000-0000-0000-000000000001",
                "tenant@rentledger.dev",
                "Tenant",
                "TENANT",
                "P302",
                "access",
                -5,
                secret
        );
        assertThat(AuthCrypto.verifyJwt(expired, secret)).isEmpty();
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
