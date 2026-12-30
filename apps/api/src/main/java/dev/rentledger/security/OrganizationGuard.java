package dev.rentledger.security;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * Nobody touches what belongs to another landlord. The answer is the same as for something that does not exist.
 * It reads only the owner, which never changes, so it runs before the locks: loading the record here would make
 * JPA hand out that older copy again after the lock.
 */
@Component
public class OrganizationGuard {

    public static class NotFoundException extends IllegalArgumentException {
        public NotFoundException(String what) {
            super(what + " not found");
        }
    }

    private final JdbcClient jdbc;

    public OrganizationGuard(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void building(AuthPrincipal actor, UUID id) {
        require(actor, "Building", owner("SELECT organization_id FROM buildings WHERE id = ?", id));
    }

    public void lease(AuthPrincipal actor, UUID id) {
        require(actor, "Lease", owner("SELECT b.organization_id FROM unit_leases l JOIN buildings b ON b.id = l.building_id WHERE l.id = ?", id));
    }

    public void invoice(AuthPrincipal actor, UUID id) {
        require(actor, "Invoice", ownerOfInvoice(id));
    }

    public void transfer(AuthPrincipal actor, UUID id) {
        require(actor, "Transfer", owner("SELECT organization_id FROM bank_webhook_events WHERE id = ? AND organization_id IS NOT NULL", id));
    }

    public Optional<UUID> ownerOfInvoice(UUID id) {
        return owner("SELECT b.organization_id FROM invoices i JOIN buildings b ON b.id = i.building_id WHERE i.id = ?", id);
    }

    private Optional<UUID> owner(String sql, UUID id) {
        return jdbc.sql(sql).param(id).query(UUID.class).optional();
    }

    private static void require(AuthPrincipal actor, String what, Optional<UUID> owner) {
        if (owner.isEmpty() || !owner.get().equals(actor.organizationId())) throw new NotFoundException(what);
    }
}
