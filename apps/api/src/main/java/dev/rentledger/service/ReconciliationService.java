package dev.rentledger.service;

import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.entity.*;
import dev.rentledger.repo.*;
import dev.rentledger.security.AuthService;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Concurrency-Safe Idempotent Bank/SePay Webhook Auto-Reconciliation Service:
 * - Acquires PostgreSQL transaction advisory lock on externalTxId so simultaneous duplicate replays never race
 * - Acquires PESSIMISTIC_WRITE row locks on Invoice & UnitLease to prevent lost payment/credit updates
 * - Handles Exact, Partial (regenerates VietQR with remaining due), Overpayment (Account 2100), Unmatched, and Manual Match
 */
@Service
public class ReconciliationService {

    public record BankWebhookPayload(
            String externalTxId,
            String bankCode,
            long amountVnd,
            String memo
    ) {}

    public record ReconciliationResult(
            boolean deduplicated,
            String outcome,
            String externalTxId,
            String extractedRefCode,
            UUID invoiceId,
            String invoiceStatus,
            long appliedToInvoiceVnd,
            long overpaymentCreditedVnd,
            long remainingDueVnd
    ) {}

    private final BankWebhookEventRepository webhookRepo;
    private final InvoiceRepository invoiceRepo;
    private final UnitLeaseRepository leaseRepo;
    private final BuildingRepository buildingRepo;
    private final LedgerService ledgerService;
    private final AuthService authService;
    private final EntityManager entityManager;

    public ReconciliationService(
            BankWebhookEventRepository webhookRepo,
            InvoiceRepository invoiceRepo,
            UnitLeaseRepository leaseRepo,
            BuildingRepository buildingRepo,
            LedgerService ledgerService,
            AuthService authService,
            EntityManager entityManager
    ) {
        this.webhookRepo = webhookRepo;
        this.invoiceRepo = invoiceRepo;
        this.leaseRepo = leaseRepo;
        this.buildingRepo = buildingRepo;
        this.ledgerService = ledgerService;
        this.authService = authService;
        this.entityManager = entityManager;
    }

    @Transactional
    public ReconciliationResult reconcileBankTransfer(BankWebhookPayload payload) {
        if (payload.externalTxId() == null || payload.externalTxId().isBlank()) {
            throw new IllegalArgumentException("externalTxId is required");
        }
        if (payload.amountVnd() <= 0) {
            throw new IllegalArgumentException("amountVnd must be positive");
        }

        // Serialize concurrent webhook replays sharing the same externalTxId cleanly at PostgreSQL level
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(hashtext(:txKey))")
                .setParameter("txKey", "tx:" + payload.externalTxId().trim())
                .getSingleResult();

        // 1. Idempotency check: return prior reconciliation result without double-posting
        Optional<BankWebhookEvent> existing = webhookRepo.findByExternalTxId(payload.externalTxId());
        if (existing.isPresent()) {
            BankWebhookEvent prev = existing.get();
            long remaining = 0L;
            String status = "UNMATCHED";
            if (prev.getMatchedInvoiceId() != null) {
                Invoice inv = invoiceRepo.findById(prev.getMatchedInvoiceId()).orElse(null);
                if (inv != null) {
                    remaining = inv.getAmountDueVnd();
                    status = inv.getStatus();
                }
            }
            return new ReconciliationResult(
                    true,
                    prev.getOutcome(),
                    prev.getExternalTxId(),
                    prev.getExtractedRefCode(),
                    prev.getMatchedInvoiceId(),
                    status,
                    Math.max(0L, prev.getAmountVnd() - prev.getOverpaymentVnd()),
                    prev.getOverpaymentVnd(),
                    remaining
            );
        }

        // 2. Extract canonical RL... reference from messy bank transfer description
        Optional<String> extractedRef = VietQrGenerator.extractReferenceCode(payload.memo());
        Optional<Invoice> lockedInvoice = extractedRef
                .flatMap(invoiceRepo::findByReferenceCodeForUpdate)
                .filter(inv -> !"VOIDED".equals(inv.getStatus()));

        BankWebhookEvent event = new BankWebhookEvent();
        event.setExternalTxId(payload.externalTxId());
        event.setBankCode(payload.bankCode() != null && !payload.bankCode().isBlank() ? payload.bankCode() : "MB");
        event.setAmountVnd(payload.amountVnd());
        event.setRawMemo(payload.memo() != null ? payload.memo() : "");
        event.setExtractedRefCode(extractedRef.orElse(null));

        if (lockedInvoice.isEmpty()) {
            event.setOutcome("UNMATCHED");
            event.setOverpaymentVnd(0L);
            webhookRepo.save(event);
            return new ReconciliationResult(
                    false, "UNMATCHED", payload.externalTxId(), extractedRef.orElse(null),
                    null, "UNMATCHED", 0L, 0L, 0L
            );
        }

        return applyPaymentToLockedInvoice(event, lockedInvoice.get(), null);
    }

    /**
     * Manual Reconciliation Queue: matches an UNMATCHED bank transfer to a chosen invoice
     * under PESSIMISTIC_WRITE locks on both the webhook event and invoice.
     */
    @Transactional
    public ReconciliationResult manualMatchUnmatchedWebhook(UUID eventId, UUID invoiceId, String actorEmail) {
        BankWebhookEvent event = webhookRepo.findByIdForUpdate(eventId)
                .orElseThrow(() -> new IllegalArgumentException("Webhook event not found: " + eventId));
        if (!"UNMATCHED".equals(event.getOutcome())) {
            throw new IllegalStateException("Webhook event " + event.getExternalTxId() + " is already reconciled (" + event.getOutcome() + ")");
        }

        Invoice invoice = invoiceRepo.findByIdForUpdate(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));
        if ("VOIDED".equals(invoice.getStatus())) {
            throw new IllegalArgumentException("Cannot match payment to a VOIDED invoice");
        }

        ReconciliationResult res = applyPaymentToLockedInvoice(event, invoice, actorEmail);
        authService.recordAudit(
                actorEmail,
                "webhook.manual_matched",
                "webhook",
                event.getExternalTxId(),
                "Matched " + event.getAmountVnd() + " VND to invoice " + invoice.getReferenceCode()
        );
        return res;
    }

    public List<BankWebhookEvent> listUnmatched() {
        return webhookRepo.findByOutcomeOrderByReceivedAtDesc("UNMATCHED");
    }

    private ReconciliationResult applyPaymentToLockedInvoice(
            BankWebhookEvent event,
            Invoice invoice,
            String manualActorEmail
    ) {
        long currentDue = invoice.getAmountDueVnd();
        long appliedToInvoice = Math.min(currentDue, event.getAmountVnd());
        long overpayment = Math.max(0L, event.getAmountVnd() - appliedToInvoice);

        invoice.setPaidAmountVnd(invoice.getPaidAmountVnd() + appliedToInvoice);
        long newRemaining = invoice.getAmountDueVnd();

        String outcome;
        if (newRemaining == 0L) {
            invoice.setStatus("PAID");
            invoice.setPaidAt(Instant.now());
            if (manualActorEmail != null) {
                outcome = "MANUALLY_RECONCILED";
            } else {
                outcome = overpayment > 0 ? "RECONCILED_OVERPAID" : "RECONCILED_FULL";
            }
        } else {
            invoice.setStatus("PARTIALLY_PAID");
            outcome = manualActorEmail != null ? "MANUALLY_RECONCILED" : "RECONCILED_PARTIAL";
            buildingRepo.findById(invoice.getBuildingId()).ifPresent(b ->
                    invoice.setVietqrPayload(VietQrGenerator.buildDynamicPayload(
                            b.getBankBin(), b.getBankAccountNo(), newRemaining, invoice.getReferenceCode()
                    ))
            );
        }
        invoiceRepo.save(invoice);

        // Lock lease before crediting overpayment surplus to Account 2100 Liability
        if (overpayment > 0L) {
            leaseRepo.findByIdForUpdate(invoice.getLeaseId()).ifPresent(lease -> {
                lease.setCreditBalanceVnd(lease.getCreditBalanceVnd() + overpayment);
                leaseRepo.save(lease);
            });
        }

        // Post balanced Double-Entry Accounting Journal Entry
        JournalEntry je = new JournalEntry();
        je.setBuildingId(invoice.getBuildingId());
        je.setInvoiceId(invoice.getId());
        je.setEventType(
                manualActorEmail != null
                        ? "MANUAL_RECONCILIATION"
                        : (overpayment > 0 ? "OVERPAYMENT_CREDIT" : "PAYMENT_RECONCILED")
        );
        je.setExternalRef(event.getExternalTxId());
        je.setDescription(
                (manualActorEmail != null ? "Manual match (" + manualActorEmail + ") " : "Bank transfer ")
                        + event.getExternalTxId() + " reconciled to " + invoice.getReferenceCode()
                        + " (" + invoice.getUnitCode() + ")"
        );
        je.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", event.getAmountVnd(), 0L);
        if (appliedToInvoice > 0) {
            je.addLine(LedgerService.ACC_AR, "Accounts Receivable", 0L, appliedToInvoice);
        }
        if (overpayment > 0) {
            je.addLine(LedgerService.ACC_TENANT_CREDIT, "Tenant Advance Credit Liability", 0L, overpayment);
        }
        ledgerService.postBalanced(je);

        event.setMatchedInvoiceId(invoice.getId());
        event.setExtractedRefCode(invoice.getReferenceCode());
        event.setOutcome(outcome);
        event.setOverpaymentVnd(overpayment);
        event.setManuallyMatchedBy(manualActorEmail);
        event.setMatchedAt(Instant.now());
        webhookRepo.save(event);

        return new ReconciliationResult(
                false,
                outcome,
                event.getExternalTxId(),
                invoice.getReferenceCode(),
                invoice.getId(),
                invoice.getStatus(),
                appliedToInvoice,
                overpayment,
                newRemaining
        );
    }
}
