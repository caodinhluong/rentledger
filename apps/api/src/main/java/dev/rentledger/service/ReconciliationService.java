package dev.rentledger.service;

import dev.rentledger.domain.TransferMemo;
import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.entity.*;
import dev.rentledger.repo.*;
import dev.rentledger.security.AuthPrincipal;
import dev.rentledger.security.AuthService;
import dev.rentledger.security.OrganizationGuard;
import jakarta.persistence.EntityManager;
import jakarta.validation.constraints.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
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
            /** Where the money arrived. It tells the building of a transfer without a reference code, and which landlord got it. Whatever it holds is accepted. */
            Object accountNo
    ) {
        /** PostgreSQL cannot store NUL, and a transfer must not get lost over its memo. */
        public BankWebhookPayload {
            bankCode = bankCode == null ? null : bankCode.replace("\0", "");
            memo = memo == null ? null : memo.replace("\0", "");
        }

        String account() {
            String text = accountNo == null ? "" : accountNo.toString().replace("\0", "").trim();
            return text.isEmpty() ? null : text.substring(0, Math.min(text.length(), 255));
        }
    }

    /** What the invoice did not need is credited, and surplusPaidVnd of that has paid other open invoices of the lease. */
    public record ReconciliationResult(
            boolean deduplicated,
            String outcome,
            String externalTxId,
            String extractedRefCode,
            UUID invoiceId,
            String invoiceStatus,
            long appliedToInvoiceVnd,
            long overpaymentCreditedVnd,
            long surplusPaidVnd,
            long remainingDueVnd
    ) {}

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    private final BankWebhookEventRepository webhookRepo;
    private final InvoiceRepository invoiceRepo;
    private final UnitLeaseRepository leaseRepo;
    private final BuildingRepository buildingRepo;
    private final SurplusPaymentRepository surplusRepo;
    private final TenantCredit tenantCredit;
    private final LeaseLocks locks;
    private final BankAccounts accounts;
    private final LedgerService ledgerService;
    private final AuthService authService;
    private final OrganizationGuard guard;
    private final EntityManager entityManager;

    public ReconciliationService(
            BankWebhookEventRepository webhookRepo,
            InvoiceRepository invoiceRepo,
            UnitLeaseRepository leaseRepo,
            BuildingRepository buildingRepo,
            SurplusPaymentRepository surplusRepo,
            TenantCredit tenantCredit,
            LeaseLocks locks,
            BankAccounts accounts,
            LedgerService ledgerService,
            AuthService authService,
            OrganizationGuard guard,
            EntityManager entityManager
    ) {
        this.webhookRepo = webhookRepo;
        this.invoiceRepo = invoiceRepo;
        this.leaseRepo = leaseRepo;
        this.buildingRepo = buildingRepo;
        this.surplusRepo = surplusRepo;
        this.tenantCredit = tenantCredit;
        this.locks = locks;
        this.accounts = accounts;
        this.ledgerService = ledgerService;
        this.authService = authService;
        this.guard = guard;
        this.entityManager = entityManager;
    }

    /** From the operator, who speaks for every account on this server. */
    @Transactional
    public ReconciliationResult reconcileBankTransfer(BankWebhookPayload payload) {
        return reconcile(payload, null);
    }

    /** From a landlord, who may claim anything but only speaks for themselves. It stays with them, whatever account it names. */
    @Transactional
    public ReconciliationResult reconcileReportedTransfer(BankWebhookPayload payload, UUID landlord) {
        return reconcile(payload, landlord);
    }

    private ReconciliationResult reconcile(BankWebhookPayload payload, UUID reporter) {
        String externalTxId = payload.externalTxId().trim();

        // Serialize concurrent webhook replays sharing the same externalTxId cleanly at PostgreSQL level
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(hashtext(:txKey))")
                .setParameter("txKey", "tx:" + externalTxId)
                .getSingleResult();

        // 1. Idempotency check: return prior reconciliation result without double-posting
        Optional<BankWebhookEvent> existing = webhookRepo.findByExternalTxId(externalTxId);
        if (existing.isPresent()) {
            BankWebhookEvent prev = existing.get();
            if (prev.getAmountVnd() != payload.amountVnd()) {
                log.warn("Transfer {} came again with {} VND instead of {}. It counts as the same one", externalTxId, payload.amountVnd(), prev.getAmountVnd());
            }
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
                    surplusRepo.findByTransferId(prev.getId()).stream().mapToLong(SurplusPayment::getAmountVnd).sum(),
                    remaining
            );
        }

        // 2. Find the invoices whose code is in the text of the bank
        String account = payload.account();
        UUID receiver = (reporter == null ? receiverOf(account) : accounts.receiverAt(account).filter(reporter::equals)).orElse(null);
        // If the operator sends no account, nobody can tell whose it is, and the code decides
        boolean mayPay = receiver != null || reporter == null && account == null;
        UUID within = receiver != null ? receiver : reporter;
        List<InvoiceRepository.Named> all = named(payload.memo(), within);
        if (mayPay && all.size() > 1) {
            // Another transfer may be paying one of them right now, so choose when nobody can change them
            all.stream().map(InvoiceRepository.Named::getLeaseId).distinct().sorted().forEach(locks::lease);
            all = named(payload.memo(), within);
        }
        Optional<InvoiceRepository.Named> named = all.stream().findFirst();
        UUID creditor = named.map(InvoiceRepository.Named::getOrganizationId).orElse(null);
        Optional<String> extractedRef = named.map(InvoiceRepository.Named::getReferenceCode).or(() -> VietQrGenerator.extractReferenceCode(payload.memo()));
        Optional<LeaseLocks.Locked> locked = named
                .filter(i -> mayPay)
                .map(i -> locks.invoice(i.getId()))
                .filter(l -> !"VOIDED".equals(l.invoice().getStatus()));

        BankWebhookEvent event = new BankWebhookEvent();
        event.setExternalTxId(externalTxId);
        event.setBankCode(payload.bankCode() != null && !payload.bankCode().isBlank() ? payload.bankCode() : "MB");
        event.setAmountVnd(payload.amountVnd());
        event.setAccountNo(account);
        event.setRawMemo(payload.memo() != null ? payload.memo() : "");
        event.setExtractedRefCode(extractedRef.orElse(null));

        if (locked.isEmpty()) {
            event.setOutcome("UNMATCHED");
            event.setOverpaymentVnd(0L);
            // To an unknown account, but with a code: its landlord decides. It is in no ledger until then
            event.setOrganizationId(receiver != null ? receiver : reporter != null ? reporter : creditor);
            if (event.getOrganizationId() == null) {
                log.warn("Transfer {} names no invoice and no account that a landlord here has. Nobody sees it until it is assigned", externalTxId);
            }
            receivingBuilding(receiver, account).ifPresent(b -> {
                event.setBuildingId(b.getId());
                JournalEntry je = suspenseEntry(event, "TRANSFER_UNMATCHED", "Bank transfer " + externalTxId + " waits for its invoice");
                je.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", event.getAmountVnd(), 0L);
                je.addLine(LedgerService.ACC_UNIDENTIFIED, "Unidentified Transfers", 0L, event.getAmountVnd());
                ledgerService.postBalanced(je);
            });
            webhookRepo.save(event);
            return new ReconciliationResult(
                    false, "UNMATCHED", externalTxId, extractedRef.orElse(null),
                    null, "UNMATCHED", 0L, 0L, 0L, 0L
            );
        }

        return applyPayment(event, locked.get(), null);
    }

    /**
     * Manual Reconciliation Queue: matches an UNMATCHED bank transfer to a chosen invoice
     * under PESSIMISTIC_WRITE locks on both the webhook event and invoice.
     */
    @Transactional
    public ReconciliationResult manualMatchUnmatchedWebhook(UUID eventId, UUID invoiceId, AuthPrincipal actor) {
        guard.transfer(actor, eventId);
        guard.invoice(actor, invoiceId);
        BankWebhookEvent event = lockWaiting(eventId);
        LeaseLocks.Locked locked = locks.invoice(invoiceId);
        Invoice invoice = locked.invoice();
        if ("VOIDED".equals(invoice.getStatus())) {
            throw new IllegalArgumentException("Cannot match payment to a VOIDED invoice");
        }

        ReconciliationResult res = applyPayment(event, locked, actor.email());
        authService.recordAudit(
                actor,
                "webhook.manual_matched",
                "webhook",
                event.getExternalTxId(),
                "Matched " + event.getAmountVnd() + " VND to invoice " + invoice.getReferenceCode()
        );
        return res;
    }

    /** Money that pays for nothing here: it went back to the sender, or it is private money on the same account. */
    @Transactional
    public BankWebhookEvent returnUnmatchedTransfer(UUID eventId, String reason, AuthPrincipal actor) {
        guard.transfer(actor, eventId);
        BankWebhookEvent event = lockWaiting(eventId);
        if (event.getBuildingId() != null) {
            releaseFromSuspense(event, "TRANSFER_RETURNED", "Bank transfer " + event.getExternalTxId() + " taken out: " + reason.trim());
        }
        event.setOutcome("RETURNED");
        event.setManuallyMatchedBy(actor.email());
        event.setMatchedAt(Instant.now());
        authService.recordAudit(actor, "webhook.returned", "webhook", event.getExternalTxId(),
                event.getAmountVnd() + " VND: " + reason.trim());
        return webhookRepo.save(event);
    }

    /**
     * The transfer paid for something else: it waits again, as if nobody had recognised it.
     * The invoice may belong to a settled lease. Then its debt is open again, and the deposit is gone already.
     */
    @Transactional
    public BankWebhookEvent undoMatch(UUID eventId, String reason, AuthPrincipal actor) {
        guard.transfer(actor, eventId);
        BankWebhookEvent event = lock(eventId);
        if (event.getMatchedInvoiceId() == null) {
            throw new IllegalStateException("Transfer " + event.getExternalTxId() + " is not matched (" + event.getOutcome() + ")");
        }
        LeaseLocks.Locked locked = locks.invoice(event.getMatchedInvoiceId());
        Invoice invoice = locked.invoice();
        UnitLease lease = locked.lease();
        Building building = buildingRepo.findById(invoice.getBuildingId()).orElseThrow();
        List<SurplusPayment> parts = surplusRepo.findByTransferId(event.getId());
        long credit = event.getOverpaymentVnd();
        long applied = event.getAmountVnd() - credit;
        long stillCredit = credit - parts.stream().mapToLong(SurplusPayment::getAmountVnd).sum();
        if (stillCredit > lease.getCreditBalanceVnd()) {
            throw new IllegalStateException(stillCredit + " VND of this transfer became credit of " + lease.getUnitCode()
                    + ", and " + lease.getCreditBalanceVnd() + " VND of credit is left. The rest was used or paid back");
        }
        for (SurplusPayment part : parts) {
            Invoice other = invoiceRepo.findByIdForUpdate(part.getInvoiceId()).orElseThrow();
            tenantCredit.takeBack(other, lease, building, part.getAmountVnd(),
                    "Rest of bank transfer " + event.getExternalTxId() + " taken back from " + other.getReferenceCode());
        }
        surplusRepo.deleteAll(parts);

        JournalEntry je = new JournalEntry();
        je.setBuildingId(invoice.getBuildingId());
        je.setInvoiceId(invoice.getId());
        je.setEventType("MATCH_UNDONE");
        je.setExternalRef(event.getExternalTxId());
        je.setDescription("Bank transfer " + event.getExternalTxId() + " was not for " + invoice.getReferenceCode()
                + " (" + invoice.getUnitCode() + "): " + reason.trim());
        if (applied > 0L) {
            invoice.takeBackPayment(applied);
            invoice.refreshQr(building);
            invoiceRepo.save(invoice);
            je.addLine(LedgerService.ACC_AR, "Accounts Receivable", applied, 0L);
        }
        if (credit > 0L) {
            lease.setCreditBalanceVnd(lease.getCreditBalanceVnd() - credit);
            leaseRepo.save(lease);
            je.addLine(LedgerService.ACC_TENANT_CREDIT, "Tenant Advance Credit Liability", credit, 0L);
        }
        je.addLine(LedgerService.ACC_UNIDENTIFIED, "Unidentified Transfers", 0L, event.getAmountVnd());
        ledgerService.postBalanced(je);

        event.setOutcome("UNMATCHED");
        event.setMatchedInvoiceId(null);
        event.setBuildingId(invoice.getBuildingId());
        event.setExtractedRefCode(named(event.getRawMemo(), event.getOrganizationId()).stream().findFirst().map(InvoiceRepository.Named::getReferenceCode)
                .or(() -> VietQrGenerator.extractReferenceCode(event.getRawMemo())).orElse(null));
        event.setOverpaymentVnd(0L);
        event.setManuallyMatchedBy(null);
        event.setMatchedAt(null);
        authService.recordAudit(actor, "webhook.match_undone", "webhook", event.getExternalTxId(),
                event.getAmountVnd() + " VND was matched to " + invoice.getReferenceCode() + ": " + reason.trim());
        return webhookRepo.save(event);
    }

    public List<BankWebhookEvent> transfersOf(UUID invoiceId) {
        return webhookRepo.findByMatchedInvoiceIdOrderByReceivedAtDesc(invoiceId);
    }

    public List<SurplusPaymentRepository.Surplus> surplusOf(UUID invoiceId) {
        return surplusRepo.findOfInvoice(invoiceId);
    }

    private BankWebhookEvent lock(UUID eventId) {
        return webhookRepo.findByIdForUpdate(eventId)
                .orElseThrow(() -> new IllegalArgumentException("Webhook event not found: " + eventId));
    }

    private BankWebhookEvent lockWaiting(UUID eventId) {
        BankWebhookEvent event = lock(eventId);
        if (!"UNMATCHED".equals(event.getOutcome())) {
            throw new IllegalStateException("Webhook event " + event.getExternalTxId() + " is already reconciled (" + event.getOutcome() + ")");
        }
        return event;
    }

    /** Whose money arrived: the landlord with this account. With one landlord on the server it is theirs in any case. */
    private Optional<UUID> receiverOf(String account) {
        return Optional.ofNullable(account).flatMap(accounts::receiverAt).or(authService::onlyOrganization);
    }

    /**
     * The invoices whose code is in the text, the best one first: one that still asks for money, then the first in the text.
     * If it is known whose transfer it is, only theirs. Otherwise a tenant could send the rent to an account of their own that is
     * registered here, with the code of another landlord, and that invoice would be paid. And a landlord could try out codes.
     */
    private List<InvoiceRepository.Named> named(String memo, UUID within) {
        List<String> codes = new TransferMemo(memo).codes();
        if (codes.isEmpty()) return List.of();
        List<InvoiceRepository.Named> found = invoiceRepo.findNamed(codes).stream()
                .filter(i -> within == null || within.equals(i.getOrganizationId())).toList();
        // The code of unit P3 can be the beginning of one of unit P302
        return found.stream().filter(i -> found.stream().noneMatch(longer -> longer != i && longer.getReferenceCode().startsWith(i.getReferenceCode())))
                .sorted(Comparator
                        .comparing((InvoiceRepository.Named i) -> switch (i.getStatus()) { case "VOIDED" -> 2; case "PAID" -> 1; default -> 0; })
                        .thenComparing(i -> codes.indexOf(i.getReferenceCode()))).toList();
    }

    /** Without a known account it is the first building. Matching the transfer moves the money if that was wrong. */
    private Optional<Building> receivingBuilding(UUID organizationId, String account) {
        if (organizationId == null) return Optional.empty();
        List<Building> all = buildingRepo.findByOrganizationIdOrderByCreatedAtAsc(organizationId);
        return all.stream().filter(b -> b.getBankAccountNo().equalsIgnoreCase(account)).findFirst().or(() -> all.stream().findFirst());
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

    public List<BankWebhookEvent> listUnmatched(UUID organizationId) {
        return webhookRepo.findByOrganizationIdAndOutcomeOrderByReceivedAtDesc(organizationId, "UNMATCHED");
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
        event.setOrganizationId(guard.ownerOfInvoice(invoice.getId()).orElseThrow());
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
        long surplusPaid = overpayment > 0L ? payOpenInvoices(event, lease, overpayment) : 0L;

        return new ReconciliationResult(
                false,
                outcome,
                event.getExternalTxId(),
                invoice.getReferenceCode(),
                invoice.getId(),
                invoice.getStatus(),
                appliedToInvoice,
                overpayment,
                surplusPaid,
                newRemaining
        );
    }

    /**
     * Mostly a tenant who used the code of last month again, or paid two months at once. What the text names first, then the oldest month.
     * If it also names an open invoice of another tenant, the rest is probably for that one, and a person decides.
     * Only this money: credit from before may be there because the landlord did not want to use it.
     */
    private long payOpenInvoices(BankWebhookEvent event, UnitLease lease, long surplus) {
        Building building = buildingRepo.findById(lease.getBuildingId()).orElseThrow();
        List<InvoiceRepository.Named> named = named(event.getRawMemo(), event.getOrganizationId());
        boolean namesThisLease = named.stream().anyMatch(i -> i.getLeaseId().equals(lease.getId()));
        if (namesThisLease && named.stream().anyMatch(i -> !i.getLeaseId().equals(lease.getId()) && !List.of("PAID", "VOIDED").contains(i.getStatus()))) {
            return 0L;
        }
        List<UUID> namedIds = named.stream().map(InvoiceRepository.Named::getId).toList();
        List<Invoice> openInvoices = locks.openInvoices(lease).stream().sorted(Comparator.comparing(i -> !namedIds.contains(i.getId()))).toList();
        long left = surplus;
        for (Invoice open : openInvoices) {
            long part = Math.min(left, open.getAmountDueVnd());
            if (part <= 0L) continue;
            tenantCredit.pay(open, lease, building, part,
                    "Rest of bank transfer " + event.getExternalTxId() + " (" + part + " VND) paid " + open.getReferenceCode());
            surplusRepo.save(new SurplusPayment(event.getId(), open.getId(), part));
            left -= part;
        }
        return surplus - left;
    }
}
