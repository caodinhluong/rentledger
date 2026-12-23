package dev.rentledger.repo;

import dev.rentledger.entity.Invoice;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InvoiceRepository extends JpaRepository<Invoice, UUID> {
    List<Invoice> findByBuildingIdOrderByIssuedAtDesc(UUID buildingId);

    List<Invoice> findByBuildingIdAndUnitCodeOrderByIssuedAtDesc(UUID buildingId, String unitCode);

    List<Invoice> findByLeaseIdAndStatusIn(UUID leaseId, List<String> statuses);

    boolean existsByLeaseIdAndBillingPeriodAndStatusNot(UUID leaseId, String billingPeriod, String status);

    Optional<Invoice> findByReferenceCode(String referenceCode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Invoice i WHERE i.id = :id")
    Optional<Invoice> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Invoice i WHERE i.referenceCode = :refCode")
    Optional<Invoice> findByReferenceCodeForUpdate(@Param("refCode") String refCode);
}
