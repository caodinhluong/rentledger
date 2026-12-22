package dev.rentledger.service;

import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.entity.*;
import dev.rentledger.repo.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Idempotent Bank/SePay Webhook Auto-Reconciliation Service:
 * - Deduplicates repeated webhook deliveries by unique externalTxId
 * - Locks target Invoice row via PESSIMISTIC_WRITE to prevent concurrent overpayment races
 * - Handles Exact, Partial (regenerates VietQR with remaining balance), Overpayment (credits Tenant Advance Liability 2100), and Unmatched transfers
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

    public ReconciliationService(
            BankWebhookEventRepository webhookRepo,
            InvoiceRepository invoiceRepo,
            UnitLeaseRepository leaseRepo,
            BuildingRepository buildingRepo,
            LedgerService ledgerService
    ) {
        this.webhookRepo = webhookRepo;
        this.invoiceRepo = invoiceRepo;
        this.leaseRepo = leaseRepo;
        this.buildingRepo = buildingRepo;
        this.ledgerService = ledgerService;
    }

    @Transactional
    public ReconciliationResult reconcileBankTransfer(BankWebhookPayload payload) {
        if (payload.externalTxId() == null || payload.externalTxId().isBlank()) {
            throw new IllegalArgumentException("externalTxId is required");
        }
        if (payload.amountVnd() <= 0) {
            throw new IllegalArgumentException("amountVnd must be positive");
        }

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
        Optional<Invoice> lockedInvoice = extractedRef.flatMap(invoiceRepo::findByReferenceCodeForUpdate);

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

        Invoice invoice = lockedInvoice.get();
        long currentDue = invoice.getAmountDueVnd();
        long appliedToInvoice = Math.min(currentDue, payload.amountVnd());
        long overpayment = Math.max(0L, payload.amountVnd() - appliedToInvoice);

        invoice.setPaidAmountVnd(invoice.getPaidAmountVnd() + appliedToInvoice);
        long newRemaining = invoice.getAmountDueVnd();

        String outcome;
        if (newRemaining == 0L) {
            invoice.setStatus("PAID");
            invoice.setPaidAt(Instant.now());
            outcome = overpayment > 0 ? "RECONCILED_OVERPAID" : "RECONCILED_FULL";
        } else {
            invoice.setStatus("PARTIALLY_PAID");
            outcome = "RECONCILED_PARTIAL";
            // Regenerate dynamic VietQR payload with exact remaining balance!
            buildingRepo.findById(invoice.getBuildingId()).ifPresent(b ->
                    invoice.setVietqrPayload(VietQrGenerator.buildDynamicPayload(
                            b.getBankBin(), b.getBankAccountNo(), newRemaining, invoice.getReferenceCode()
                    ))
            );
        }
        invoiceRepo.save(invoice);

        // Credit any excess overpayment to the tenant's lease advance balance
        if (overpayment > 0L) {
            leaseRepo.findById(invoice.getLeaseId()).ifPresent(lease -> {
                lease.setCreditBalanceVnd(lease.getCreditBalanceVnd() + overpayment);
                leaseRepo.save(lease);
            });
        }

        // 3. Post balanced Double-Entry Accounting Journal Entry
        // DEBIT Bank Cash (1100) for full incoming transfer
        // CREDIT Accounts Receivable (1200) for amount applied to invoice
        // CREDIT Tenant Advance Credit Liability (2100) for any overpayment surplus
        JournalEntry je = new JournalEntry();
        je.setBuildingId(invoice.getBuildingId());
        je.setInvoiceId(invoice.getId());
        je.setEventType(overpayment > 0 ? "OVERPAYMENT_CREDIT" : "PAYMENT_RECONCILED");
        je.setExternalRef(payload.externalTxId());
        je.setDescription("Bank transfer " + payload.externalTxId() + " reconciled to " + invoice.getReferenceCode() + " (" + invoice.getUnitCode() + ")");
        je.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", payload.amountVnd(), 0L);
        if (appliedToInvoice > 0) {
            je.addLine(LedgerService.ACC_AR, "Accounts Receivable", 0L, appliedToInvoice);
        }
        if (overpayment > 0) {
            je.addLine(LedgerService.ACC_TENANT_CREDIT, "Tenant Advance Credit Liability", 0L, overpayment);
        }
        ledgerService.postBalanced(je);

        event.setMatchedInvoiceId(invoice.getId());
        event.setOutcome(outcome);
        event.setOverpaymentVnd(overpayment);
        webhookRepo.save(event);

        return new ReconciliationResult(
                false,
                outcome,
                payload.externalTxId(),
                invoice.getReferenceCode(),
                invoice.getId(),
                invoice.getStatus(),
                appliedToInvoice,
                overpayment,
                newRemaining
        );
    }
}
