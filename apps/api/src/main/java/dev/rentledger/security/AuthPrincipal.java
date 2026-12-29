package dev.rentledger.security;

import java.util.UUID;

/** Who sends the request, as the database knows them now. A tenant without a lease sees nothing. */
public record AuthPrincipal(
        UUID userId,
        String email,
        String role,
        UUID leaseId,
        UUID organizationId,
        UUID sessionId
) {
    public static final String SYSTEM = "system";

    /** The application itself, for one landlord. */
    public static AuthPrincipal system(UUID organizationId) {
        return new AuthPrincipal(null, SYSTEM, "LANDLORD", null, organizationId, null);
    }

    public boolean isSystem() {
        return userId == null;
    }

    public boolean isTenant() {
        return "TENANT".equalsIgnoreCase(role);
    }

    public boolean hasAtLeast(String requiredRole) {
        return AuthCrypto.hasRole(role, requiredRole);
    }
}
