package dev.rentledger.repo;

import dev.rentledger.entity.BankWebhookEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BankWebhookEventRepository extends JpaRepository<BankWebhookEvent, UUID> {
    Optional<BankWebhookEvent> findByExternalTxId(String externalTxId);
    List<BankWebhookEvent> findTop30ByOrderByReceivedAtDesc();
}
