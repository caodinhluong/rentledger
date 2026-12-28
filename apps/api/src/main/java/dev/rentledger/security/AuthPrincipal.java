package dev.rentledger.security;

import java.util.UUID;

/** Who sends the request, as the database knows them now. A tenant without a lease sees nothing. */
public record AuthPrincipal(
        UUID userId,
        String email,
        String role,
        UUID leaseId
) {
    public boolean isTenant() {
        return "TENANT".equalsIgnoreCase(role);
    }

    public boolean hasAtLeast(String requiredRole) {
        return AuthCrypto.hasRole(role, requiredRole);
    }
}
