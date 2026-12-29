package dev.rentledger.repo;

import dev.rentledger.entity.BankWebhookEvent;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BankWebhookEventRepository extends JpaRepository<BankWebhookEvent, UUID> {
    Optional<BankWebhookEvent> findByExternalTxId(String externalTxId);

    List<BankWebhookEvent> findTop30ByOrganizationIdOrderByReceivedAtDesc(UUID organizationId);

    List<BankWebhookEvent> findByOrganizationIdAndOutcomeOrderByReceivedAtDesc(UUID organizationId, String outcome);

    List<BankWebhookEvent> findByMatchedInvoiceIdOrderByReceivedAtDesc(UUID invoiceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM BankWebhookEvent e WHERE e.id = :id")
    Optional<BankWebhookEvent> findByIdForUpdate(@Param("id") UUID id);
}
