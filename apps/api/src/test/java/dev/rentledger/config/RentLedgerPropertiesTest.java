package dev.rentledger.config;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RentLedgerPropertiesTest {

    private static final String GOOD = "0123456789abcdef0123456789abcdef";

    private static RentLedgerProperties with(String webhook, String jwt) {
        return new RentLedgerProperties(webhook, jwt, "false", null, null, null);
    }

    @Test
    void refusesMissingShortAndPublishedSecrets() {
        assertThat(with(GOOD, GOOD).isDemo()).isFalse();
        for (String bad : Arrays.asList(null, "", "   ", "short", "rentledger-dev-jwt-secret-change-me", " ".repeat(40) + "short")) {
            assertThatThrownBy(() -> with(bad, GOOD)).hasMessageContaining("RENTLEDGER_WEBHOOK_SECRET");
            assertThatThrownBy(() -> with(GOOD, bad)).hasMessageContaining("RENTLEDGER_JWT_SECRET");
        }
    }

    @Test
    void demoIsTrueOrFalseAndNothingInBetween() {
        assertThat(new RentLedgerProperties(GOOD, GOOD, "TRUE", null, null, null).isDemo()).isTrue();
        for (String unclear : Arrays.asList(null, "", "1", "0", "yes", "off")) {
            assertThatThrownBy(() -> new RentLedgerProperties(GOOD, GOOD, unclear, null, null, null)).hasMessageContaining("RENTLEDGER_DEMO");
        }
    }

    @Test
    void aDemoHasNoRealLandlord() {
        assertThat(new RentLedgerProperties(GOOD, GOOD, "true", " ", "", "").isDemo()).isTrue();
        assertThatThrownBy(() -> new RentLedgerProperties(GOOD, GOOD, "true", "somebody@example.test", "", "")).hasMessageContaining("RENTLEDGER_ADMIN_EMAIL is for real use");
        assertThat(new RentLedgerProperties(GOOD, GOOD, "false", "somebody@example.test", "", "").isDemo()).isFalse();
    }
}
