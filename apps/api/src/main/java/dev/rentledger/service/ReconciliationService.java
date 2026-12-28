package dev.rentledger.service;

import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.entity.*;
import dev.rentledger.repo.*;
import dev.rentledger.security.AuthService;
import jakarta.persistence.EntityManager;
import jakarta.validation.constraints.*;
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
            @NotBlank @Size(max = 200) @Pattern(regexp = "\\P{Cntrl}*", message = "must not contain control characters") String externalTxId,
            @Size(max = 50) String bankCode,
            @Positive @Max(1_000_000_000_000L) long amountVnd,
            String memo,
            /** Where the money arrived. Tells the building of a transfer without a reference code. A hint: whatever it holds is accepted. */
            Object accountNo
    ) {
        /** PostgreSQL cannot store NUL, and a transfer must not get lost over its memo. */
        public BankWebhookPayload {
            bankCode = bankCode == null ? null : bankCode.replace("\0", "");
            memo = memo == null ? null : memo.replace("\0", "");
        }
    }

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
    private final LeaseLocks locks;
    private final LedgerService ledgerService;
    private final AuthService authService;
    private final EntityManager entityManager;

    public ReconciliationService(
            BankWebhookEventRepository webhookRepo,
            InvoiceRepository invoiceRepo,
            UnitLeaseRepository leaseRepo,
            BuildingRepository buildingRepo,
            LeaseLocks locks,
            LedgerService ledgerService,
            AuthService authService,
            EntityManager entityManager
    ) {
        this.webhookRepo = webhookRepo;
        this.invoiceRepo = invoiceRepo;
        this.leaseRepo = leaseRepo;
        this.buildingRepo = buildingRepo;
        this.locks = locks;
        this.ledgerService = ledgerService;
        this.authService = authService;
        this.entityManager = entityManager;
    }

    @Transactional
    public ReconciliationResult reconcileBankTransfer(BankWebhookPayload payload) {
        String externalTxId = payload.externalTxId().trim();

        // Serialize concurrent webhook replays sharing the same externalTxId cleanly at PostgreSQL level
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(hashtext(:txKey))")
                .setParameter("txKey", "tx:" + externalTxId)
                .getSingleResult();

        // 1. Idempotency check: return prior reconciliation result without double-posting
        Optional<BankWebhookEvent> existing = webhookRepo.findByExternalTxId(externalTxId);
        if (existing.isPresent()) {
            BankWebhookEvent prev = existing.get();
            long remaining = 0L;
            String status = prev.getOutcome();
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
                    prev.getMatchedInvoiceId() == null ? 0L : prev.getAmountVnd() - prev.getOverpaymentVnd(),
                    prev.getOverpaymentVnd(),
                    remaining
            );
        }

        // 2. Extract canonical RL... reference from messy bank transfer description
        Optional<String> extractedRef = VietQrGenerator.extractReferenceCode(payload.memo());
        Optional<LeaseLocks.Locked> locked = extractedRef
                .flatMap(invoiceRepo::findIdByReferenceCode)
                .map(locks::invoice)
                .filter(l -> !"VOIDED".equals(l.invoice().getStatus()));

        BankWebhookEvent event = new BankWebhookEvent();
        event.setExternalTxId(externalTxId);
        event.setBankCode(payload.bankCode() != null && !payload.bankCode().isBlank() ? payload.bankCode() : "MB");
        event.setAmountVnd(payload.amountVnd());
        event.setRawMemo(payload.memo() != null ? payload.memo() : "");
        event.setExtractedRefCode(extractedRef.orElse(null));

        if (locked.isEmpty()) {
            event.setOutcome("UNMATCHED");
            event.setOverpaymentVnd(0L);
            receivingBuilding(payload.accountNo()).ifPresent(b -> {
                event.setBuildingId(b.getId());
                JournalEntry je = suspenseEntry(event, "TRANSFER_UNMATCHED", "Bank transfer " + externalTxId + " waits for its invoice");
                je.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", event.getAmountVnd(), 0L);
                je.addLine(LedgerService.ACC_UNIDENTIFIED, "Unidentified Transfers", 0L, event.getAmountVnd());
                ledgerService.postBalanced(je);
            });
            webhookRepo.save(event);
            return new ReconciliationResult(
                    false, "UNMATCHED", externalTxId, extractedRef.orElse(null),
                    null, "UNMATCHED", 0L, 0L, 0L
            );
        }

        return applyPayment(event, locked.get(), null);
    }

    /**
     * Manual Reconciliation Queue: matches an UNMATCHED bank transfer to a chosen invoice
     * under PESSIMISTIC_WRITE locks on both the webhook event and invoice.
     */
    @Transactional
    public ReconciliationResult manualMatchUnmatchedWebhook(UUID eventId, UUID invoiceId, String actorEmail) {
        BankWebhookEvent event = lockWaiting(eventId);
        LeaseLocks.Locked locked = locks.invoice(invoiceId);
        Invoice invoice = locked.invoice();
        if ("VOIDED".equals(invoice.getStatus())) {
            throw new IllegalArgumentException("Cannot match payment to a VOIDED invoice");
        }

        ReconciliationResult res = applyPayment(event, locked, actorEmail);
        authService.recordAudit(
                actorEmail,
                "webhook.manual_matched",
                "webhook",
                event.getExternalTxId(),
                "Matched " + event.getAmountVnd() + " VND to invoice " + invoice.getReferenceCode()
        );
        return res;
    }

    /** Money that pays for nothing here: it went back to the sender, or it is private money on the same account. */
    @Transactional
    public BankWebhookEvent returnUnmatchedTransfer(UUID eventId, String reason, String actorEmail) {
        BankWebhookEvent event = lockWaiting(eventId);
        if (event.getBuildingId() != null) {
            releaseFromSuspense(event, "TRANSFER_RETURNED", "Bank transfer " + event.getExternalTxId() + " taken out: " + reason.trim());
        }
        event.setOutcome("RETURNED");
        event.setManuallyMatchedBy(actorEmail);
        event.setMatchedAt(Instant.now());
        authService.recordAudit(actorEmail, "webhook.returned", "webhook", event.getExternalTxId(),
                event.getAmountVnd() + " VND: " + reason.trim());
        return webhookRepo.save(event);
    }

    private BankWebhookEvent lockWaiting(UUID eventId) {
        BankWebhookEvent event = webhookRepo.findByIdForUpdate(eventId)
                .orElseThrow(() -> new IllegalArgumentException("Webhook event not found: " + eventId));
        if (!"UNMATCHED".equals(event.getOutcome())) {
            throw new IllegalStateException("Webhook event " + event.getExternalTxId() + " is already reconciled (" + event.getOutcome() + ")");
        }
        return event;
    }

    /** Without a known account it is the first building. Matching the transfer moves the money if that was wrong. */
    private Optional<Building> receivingBuilding(Object accountNo) {
        List<Building> all = buildingRepo.findAllByOrderByCreatedAtAsc();
        return all.stream().filter(b -> b.getBankAccountNo().equals(String.valueOf(accountNo))).findFirst().or(() -> all.stream().findFirst());
    }

    private static JournalEntry suspenseEntry(BankWebhookEvent event, String type, String description) {
        JournalEntry je = new JournalEntry();
        je.setBuildingId(event.getBuildingId());
        je.setEventType(type);
        je.setExternalRef(event.getExternalTxId());
        je.setDescription(description);
        return je;
    }

    private void releaseFromSuspense(BankWebhookEvent event, String type, String description) {
        JournalEntry je = suspenseEntry(event, type, description);
        je.addLine(LedgerService.ACC_UNIDENTIFIED, "Unidentified Transfers", event.getAmountVnd(), 0L);
        je.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", 0L, event.getAmountVnd());
        ledgerService.postBalanced(je);
    }

    public List<BankWebhookEvent> listUnmatched() {
        return webhookRepo.findByOutcomeOrderByReceivedAtDesc("UNMATCHED");
    }

    private ReconciliationResult applyPayment(BankWebhookEvent event, LeaseLocks.Locked locked, String manualActorEmail) {
        Invoice invoice = locked.invoice();
        UnitLease lease = locked.lease();
        long currentDue = invoice.getAmountDueVnd();
        long appliedToInvoice = Math.min(currentDue, event.getAmountVnd());
        long overpayment = Math.max(0L, event.getAmountVnd() - appliedToInvoice);

        if (appliedToInvoice > 0L) {
            invoice.addPayment(appliedToInvoice);
            buildingRepo.findById(invoice.getBuildingId()).ifPresent(invoice::refreshQr);
        }
        long newRemaining = invoice.getAmountDueVnd();

        String outcome;
        if (newRemaining == 0L) {
            if (manualActorEmail != null) {
                outcome = "MANUALLY_RECONCILED";
            } else {
                outcome = overpayment > 0 ? "RECONCILED_OVERPAID" : "RECONCILED_FULL";
            }
        } else {
            outcome = manualActorEmail != null ? "MANUALLY_RECONCILED" : "RECONCILED_PARTIAL";
        }
        invoiceRepo.save(invoice);

        // Also for a settled lease: the money belongs to the tenant and stays visible as credit
        if (overpayment > 0L) {
            lease.setCreditBalanceVnd(lease.getCreditBalanceVnd() + overpayment);
            leaseRepo.save(lease);
        }

        // The money of a waiting transfer is in the ledger already, perhaps in that of another building
        boolean waitsHere = invoice.getBuildingId().equals(event.getBuildingId());
        if (event.getBuildingId() != null && !waitsHere) {
            releaseFromSuspense(event, "TRANSFER_REASSIGNED",
                    "Bank transfer " + event.getExternalTxId() + " belongs to another building (" + invoice.getReferenceCode() + ")");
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
        if (waitsHere) {
            je.addLine(LedgerService.ACC_UNIDENTIFIED, "Unidentified Transfers", event.getAmountVnd(), 0L);
        } else {
            je.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", event.getAmountVnd(), 0L);
        }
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
