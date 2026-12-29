package dev.rentledger.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Set;

/** The API does not start without secrets of its own: whoever knows them can sign tokens and payments. */
@ConfigurationProperties("rentledger")
public record RentLedgerProperties(
        String webhookSecret,
        String jwtSecret,
        String demo,
        String adminEmail,
        String adminPassword,
        String resetCodeFor
) {
    private static final int MIN_SECRET_LENGTH = 32;
    /** Were defaults in this public repository. */
    private static final Set<String> PUBLISHED = Set.of(
            "rentledger-dev-webhook-secret",
            "rentledger-dev-jwt-secret-change-me"
    );

    public RentLedgerProperties {
        requireSecret("RENTLEDGER_WEBHOOK_SECRET", webhookSecret);
        requireSecret("RENTLEDGER_JWT_SECRET", jwtSecret);
        if (!"true".equalsIgnoreCase(demo) && !"false".equalsIgnoreCase(demo)) {
            throw new IllegalStateException("RENTLEDGER_DEMO must be true or false");
        }
        if (Boolean.parseBoolean(demo) && adminEmail != null && !adminEmail.isBlank()) {
            throw new IllegalStateException("RENTLEDGER_ADMIN_EMAIL is for real use. Set RENTLEDGER_DEMO to false, or leave the address empty");
        }
    }

    /** @ConditionalOnProperty compares text. A demo that is "1" would be on here and off there. */
    public boolean isDemo() {
        return Boolean.parseBoolean(demo);
    }

    private static void requireSecret(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is not set. Create one with: openssl rand -hex 32");
        }
        if (PUBLISHED.contains(value.trim()) || value.trim().length() < MIN_SECRET_LENGTH) {
            throw new IllegalStateException(name + " is public or shorter than " + MIN_SECRET_LENGTH
                    + " characters. Create one with: openssl rand -hex 32");
        }
    }
}
