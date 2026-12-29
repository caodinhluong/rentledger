package dev.rentledger.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "app_users")
public class AppUser {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false)
    private String name;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(nullable = false)
    private String role = "TENANT"; // TENANT | ACCOUNTANT | LANDLORD

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "lease_id")
    private UUID leaseId; // All a TENANT can see. Comes from an invitation of the landlord

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    /** Set: this person cannot sign in any more. The account stays, because the audit trail names it. */
    @Column(name = "closed_at")
    private Instant closedAt;

    public UUID getId() { return id; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public UUID getOrganizationId() { return organizationId; }
    public void setOrganizationId(UUID organizationId) { this.organizationId = organizationId; }
    public UUID getLeaseId() { return leaseId; }
    public void setLeaseId(UUID leaseId) { this.leaseId = leaseId; }
    public Instant getCreatedAt() { return createdAt; }
    public boolean isClosed() { return closedAt != null; }
    public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }
}
