package dev.rentledger.repo;

import dev.rentledger.entity.SurplusPayment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface SurplusPaymentRepository extends JpaRepository<SurplusPayment, UUID> {

    List<SurplusPayment> findByTransferId(UUID transferId);

    List<SurplusPayment> findByInvoiceId(UUID invoiceId);

    /** The transfer is matched to matchedReference, and what was left of it paid paidReference. */
    record Surplus(UUID transferId, String externalTxId, UUID matchedInvoiceId, String matchedReference, UUID paidInvoiceId, String paidReference, long amountVnd) {}

    /** From both sides. */
    @Query("""
            SELECT new dev.rentledger.repo.SurplusPaymentRepository$Surplus(e.id, e.externalTxId, m.id, m.referenceCode, p.id, p.referenceCode, s.amountVnd)
            FROM SurplusPayment s JOIN BankWebhookEvent e ON e.id = s.transferId JOIN Invoice m ON m.id = e.matchedInvoiceId JOIN Invoice p ON p.id = s.invoiceId
            WHERE m.id = :invoiceId OR p.id = :invoiceId ORDER BY e.receivedAt DESC, p.billingPeriod, p.id""")
    List<Surplus> findOfInvoice(@Param("invoiceId") UUID invoiceId);
}
