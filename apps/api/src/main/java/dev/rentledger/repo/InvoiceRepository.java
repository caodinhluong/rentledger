package dev.rentledger.repo;

import dev.rentledger.entity.Invoice;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InvoiceRepository extends JpaRepository<Invoice, UUID> {
    List<Invoice> findByBuildingIdOrderByIssuedAtDesc(UUID buildingId);

    List<Invoice> findByLeaseIdOrderByIssuedAtDesc(UUID leaseId);

    boolean existsByLeaseIdAndKindAndStatusNotAndIssuedAtAfter(UUID leaseId, String kind, String status, Instant issuedAt);

    boolean existsByLeaseIdAndKindAndStatusNotAndBillingPeriodLessThan(UUID leaseId, String kind, String status, String billingPeriod);

    boolean existsByLeaseIdAndBillingPeriodAndKindAndStatusNot(UUID leaseId, String billingPeriod, String kind, String status);

    @Query("SELECT i.leaseId FROM Invoice i WHERE i.id = :id")
    Optional<UUID> findLeaseId(@Param("id") UUID id);

    /** Not the invoice itself: JPA would hand out this copy again after the lock. */
    interface Named {
        UUID getId();
        String getReferenceCode();
        String getStatus();
        UUID getLeaseId();
        UUID getOrganizationId();
    }

    @Query("""
            SELECT i.id AS id, i.referenceCode AS referenceCode, i.status AS status, i.leaseId AS leaseId, b.organizationId AS organizationId
            FROM Invoice i JOIN Building b ON b.id = i.buildingId WHERE i.referenceCode IN :codes""")
    List<Named> findNamed(@Param("codes") List<String> codes);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Invoice i WHERE i.id = :id")
    Optional<Invoice> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Invoice i WHERE i.leaseId = :leaseId AND i.status IN ('UNPAID', 'PARTIALLY_PAID') ORDER BY i.billingPeriod, i.id")
    List<Invoice> findOpenForUpdate(@Param("leaseId") UUID leaseId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Invoice i WHERE i.buildingId = :buildingId AND i.status IN ('UNPAID', 'PARTIALLY_PAID') ORDER BY i.id")
    List<Invoice> findOpenOfBuildingForUpdate(@Param("buildingId") UUID buildingId);
}
