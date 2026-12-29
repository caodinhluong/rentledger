package dev.rentledger.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** A code for one registration. It decides about the role and, for a tenant, about the lease. */
@Entity
@Table(name = "invitations")
public class Invitation {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "code_hash", nullable = false, unique = true)
    private String codeHash;

    @Column(nullable = false)
    private String role; // TENANT | ACCOUNTANT

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "lease_id")
    private UUID leaseId;

    @Column(name = "created_by", nullable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    @Column(name = "used_by")
    private UUID usedBy;

    protected Invitation() {}

    public Invitation(String codeHash, String role, UUID leaseId, UUID organizationId, String createdBy, Instant expiresAt) {
        this.organizationId = organizationId;
        this.codeHash = codeHash;
        this.role = role;
        this.leaseId = leaseId;
        this.createdBy = createdBy;
        this.expiresAt = expiresAt;
    }

    public boolean isOpen() {
        return usedAt == null && expiresAt.isAfter(Instant.now());
    }

    public void use(UUID userId) {
        this.usedAt = Instant.now();
        this.usedBy = userId;
    }

    public UUID getId() { return id; }
    public String getRole() { return role; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getLeaseId() { return leaseId; }
}
