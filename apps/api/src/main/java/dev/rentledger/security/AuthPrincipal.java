package dev.rentledger.security;

import java.util.UUID;

public record AuthPrincipal(
        UUID userId,
        String email,
        String name,
        String role,
        String unitCode
) {
    public boolean isTenant() {
        return "TENANT".equalsIgnoreCase(role);
    }

    public boolean hasAtLeast(String requiredRole) {
        return AuthCrypto.hasRole(role, requiredRole);
    }
}
