package dev.rentledger.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rentledger.domain.BillingEngine;
import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.entity.Building;
import dev.rentledger.entity.Invoice;
import dev.rentledger.entity.JournalEntry;
import dev.rentledger.entity.UnitLease;
import dev.rentledger.repo.BuildingRepository;
import dev.rentledger.repo.InvoiceRepository;
import dev.rentledger.repo.UnitLeaseRepository;
import dev.rentledger.security.AuthService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class BillingService {

    private final BuildingRepository buildingRepo;
    private final UnitLeaseRepository leaseRepo;
    private final InvoiceRepository invoiceRepo;
    private final LedgerService ledgerService;
    private final AuthService authService;
    private final ObjectMapper objectMapper;

    public BillingService(
            BuildingRepository buildingRepo,
            UnitLeaseRepository leaseRepo,
            InvoiceRepository invoiceRepo,
            LedgerService ledgerService,
            AuthService authService,
            ObjectMapper objectMapper
    ) {
        this.buildingRepo = buildingRepo;
        this.leaseRepo = leaseRepo;
        this.invoiceRepo = invoiceRepo;
        this.ledgerService = ledgerService;
        this.authService = authService;
        this.objectMapper = objectMapper;
    }

    public record IssueInvoiceRequest(
            UUID leaseId,
            String billingPeriod, // e.g. 2026-12
            int daysOccupied,
            int daysInMonth,
            int newElecMeter,
            int newWaterMeter,
            Boolean autoApplyCredit
    ) {
        public IssueInvoiceRequest(
                UUID leaseId,
                String billingPeriod,
                int daysOccupied,
                int daysInMonth,
                int newElecMeter,
                int newWaterMeter
        ) {
            this(leaseId, billingPeriod, daysOccupied, daysInMonth, newElecMeter, newWaterMeter, true);
        }
    }

    public record BatchBillEntry(
            UUID leaseId,
            int daysOccupied,
            int newElecMeter,
            int newWaterMeter
    ) {}

    public record BatchBillRequest(
            String billingPeriod,
            int daysInMonth,
            Boolean autoApplyCredit,
            List<BatchBillEntry> entries
    ) {}

    @Transactional
    public Invoice issueMonthlyInvoice(IssueInvoiceRequest req) {
        return issueMonthlyInvoice(req, "system");
    }

    @Transactional
    public Invoice issueMonthlyInvoice(IssueInvoiceRequest req, String actorEmail) {
        UnitLease lease = leaseRepo.findByIdForUpdate(req.leaseId())
                .orElseThrow(() -> new IllegalArgumentException("Lease not found: " + req.leaseId()));
        if (!lease.isActive()) {
            throw new IllegalArgumentException("Cannot bill an inactive/settled lease (" + lease.getUnitCode() + ")");
        }
        Building building = buildingRepo.findById(lease.getBuildingId())
                .orElseThrow(() -> new IllegalArgumentException("Building not found"));

        if (invoiceRepo.existsByLeaseIdAndBillingPeriodAndStatusNot(lease.getId(), req.billingPeriod(), "VOIDED")) {
            throw new IllegalStateException("Invoice already exists for " + lease.getUnitCode() + " in period " + req.billingPeriod());
        }

        if (req.newElecMeter() < lease.getLastElecMeter()) {
            throw new IllegalArgumentException("New electricity meter reading cannot be below previous reading (" + lease.getLastElecMeter() + ")");
        }
        if (req.newWaterMeter() < lease.getLastWaterMeter()) {
            throw new IllegalArgumentException("New water meter reading cannot be below previous reading (" + lease.getLastWaterMeter() + ")");
        }

        int prevElec = lease.getLastElecMeter();
        int prevWater = lease.getLastWaterMeter();
        int elecKwh = req.newElecMeter() - prevElec;
        int waterM3 = req.newWaterMeter() - prevWater;
        int daysInMonth = req.daysInMonth() > 0 ? req.daysInMonth() : 30;
        int daysOccupied = req.daysOccupied() > 0 ? req.daysOccupied() : daysInMonth;

        BillingEngine.InvoiceCalculation calc = BillingEngine.calculateMonthlyBill(
                lease.getMonthlyRentVnd(),
                daysOccupied,
                daysInMonth,
                elecKwh,
                building.isUseEvnProgressive(),
                building.getFlatElecPriceVnd(),
                waterM3,
                building.getWaterPriceVnd(),
                lease.getOccupants(),
                building.getServiceFeePerPersonVnd()
        );

        String periodCompact = req.billingPeriod().replace("-", "");
        String cleanUnit = lease.getUnitCode().replaceAll("[^A-Za-z0-9]", "").toUpperCase();
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 4).toUpperCase();
        String refCode = "RL" + periodCompact + cleanUnit + suffix;

        String qrPayload = VietQrGenerator.buildDynamicPayload(
                building.getBankBin(),
                building.getBankAccountNo(),
                calc.totalVnd(),
                refCode
        );

        Invoice inv = new Invoice();
        inv.setBuildingId(building.getId());
        inv.setLeaseId(lease.getId());
        inv.setUnitCode(lease.getUnitCode());
        inv.setTenantName(lease.getTenantName());
        inv.setBillingPeriod(req.billingPeriod());
        inv.setReferenceCode(refCode);
        inv.setDaysOccupied(daysOccupied);
        inv.setDaysInMonth(daysInMonth);
        inv.setRentAmountVnd(calc.rentProratedVnd());
        inv.setPrevElecMeter(prevElec);
        inv.setPrevWaterMeter(prevWater);
        inv.setElecKwh(calc.electricityKwh());
        inv.setElecAmountVnd(calc.electricityTotalVnd());
        try {
            inv.setElecBreakdownJson(objectMapper.writeValueAsString(calc.electricityTiers()));
        } catch (Exception e) {
            inv.setElecBreakdownJson("[]");
        }
        inv.setWaterM3(calc.waterM3());
        inv.setWaterAmountVnd(calc.waterTotalVnd());
        inv.setServiceFeeVnd(calc.serviceFeeVnd());
        inv.setTotalAmountVnd(calc.totalVnd());
        inv.setPaidAmountVnd(0L);
        inv.setStatus("UNPAID");
        inv.setVietqrPayload(qrPayload);

        Invoice saved = invoiceRepo.save(inv);

        // Advance stored meter readings
        lease.setLastElecMeter(req.newElecMeter());
        lease.setLastWaterMeter(req.newWaterMeter());
        leaseRepo.save(lease);

        // Post balanced Double-Entry Journal: DEBIT AR (1200) / CREDIT Rent (4100) + Utility (4200)
        JournalEntry je = new JournalEntry();
        je.setBuildingId(building.getId());
        je.setInvoiceId(saved.getId());
        je.setEventType("INVOICE_ISSUED");
        je.setExternalRef(refCode);
        je.setDescription("Issued " + req.billingPeriod() + " invoice for " + lease.getUnitCode() + " (" + lease.getTenantName() + ")");
        je.addLine(LedgerService.ACC_AR, "Accounts Receivable", calc.totalVnd(), 0L);
        if (calc.rentProratedVnd() > 0) {
            je.addLine(LedgerService.ACC_RENT_REVENUE, "Rental Revenue", 0L, calc.rentProratedVnd());
        }
        long utilityAndService = calc.electricityTotalVnd() + calc.waterTotalVnd() + calc.serviceFeeVnd();
        if (utilityAndService > 0) {
            je.addLine(LedgerService.ACC_UTILITY_REVENUE, "Utility & Service Revenue", 0L, utilityAndService);
        }
        ledgerService.postBalanced(je);

        // Auto-apply any Tenant Advance Credit Liability (Account 2100) cleanly!
        boolean shouldAutoApply = req.autoApplyCredit() == null || req.autoApplyCredit();
        if (shouldAutoApply && lease.getCreditBalanceVnd() > 0L) {
            saved = applyCreditInternal(saved, lease, building, actorEmail);
        }

        if (!"system".equals(actorEmail)) {
            authService.recordAudit(actorEmail, "invoice.issued", "invoice", saved.getReferenceCode(),
                    "Unit " + saved.getUnitCode() + " total=" + saved.getTotalAmountVnd() + " creditApplied=" + saved.getCreditAppliedVnd());
        }
        return saved;
    }

    @Transactional
    public List<Invoice> batchIssueInvoices(UUID buildingId, BatchBillRequest req, String actorEmail) {
        if (req.entries() == null || req.entries().isEmpty()) {
            throw new IllegalArgumentException("At least one lease meter entry is required");
        }
        List<Invoice> issued = new ArrayList<>();
        for (BatchBillEntry entry : req.entries()) {
            Invoice inv = issueMonthlyInvoice(
                    new IssueInvoiceRequest(
                            entry.leaseId(),
                            req.billingPeriod(),
                            entry.daysOccupied() > 0 ? entry.daysOccupied() : (req.daysInMonth() > 0 ? req.daysInMonth() : 30),
                            req.daysInMonth() > 0 ? req.daysInMonth() : 30,
                            entry.newElecMeter(),
                            entry.newWaterMeter(),
                            req.autoApplyCredit()
                    ),
                    actorEmail
            );
            if (!inv.getBuildingId().equals(buildingId)) {
                throw new IllegalArgumentException("Lease does not belong to building " + buildingId);
            }
            issued.add(inv);
        }
        return issued;
    }

    /**
     * Explicitly applies available Tenant Advance Credit Liability (Account 2100) to an open invoice.
     */
    @Transactional
    public Invoice applyTenantCredit(UUID invoiceId, String actorEmail) {
        Invoice inv = invoiceRepo.findByIdForUpdate(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found"));
        if ("PAID".equals(inv.getStatus()) || "VOIDED".equals(inv.getStatus())) {
            throw new IllegalStateException("Invoice " + inv.getReferenceCode() + " cannot accept credit (" + inv.getStatus() + ")");
        }
        UnitLease lease = leaseRepo.findByIdForUpdate(inv.getLeaseId())
                .orElseThrow(() -> new IllegalArgumentException("Lease not found"));
        if (lease.getCreditBalanceVnd() <= 0L) {
            throw new IllegalStateException("Tenant " + lease.getUnitCode() + " has no available Account 2100 credit balance");
        }
        Building building = buildingRepo.findById(inv.getBuildingId())
                .orElseThrow(() -> new IllegalArgumentException("Building not found"));

        Invoice updated = applyCreditInternal(inv, lease, building, actorEmail);
        authService.recordAudit(actorEmail, "invoice.credit_applied", "invoice", updated.getReferenceCode(),
                "Applied Account 2100 credit; new remaining due=" + updated.getAmountDueVnd());
        return updated;
    }

    private Invoice applyCreditInternal(Invoice inv, UnitLease lease, Building building, String actorEmail) {
        long due = inv.getAmountDueVnd();
        long apply = Math.min(due, lease.getCreditBalanceVnd());
        if (apply <= 0L) return inv;

        lease.setCreditBalanceVnd(lease.getCreditBalanceVnd() - apply);
        leaseRepo.save(lease);

        inv.setCreditAppliedVnd(inv.getCreditAppliedVnd() + apply);
        inv.setPaidAmountVnd(inv.getPaidAmountVnd() + apply);
        long newRemaining = inv.getAmountDueVnd();
        if (newRemaining == 0L) {
            inv.setStatus("PAID");
            inv.setPaidAt(Instant.now());
        } else {
            inv.setStatus("PARTIALLY_PAID");
            inv.setVietqrPayload(VietQrGenerator.buildDynamicPayload(
                    building.getBankBin(), building.getBankAccountNo(), newRemaining, inv.getReferenceCode()
            ));
        }
        Invoice saved = invoiceRepo.save(inv);

        // Balanced Double-Entry Offset: DEBIT 2100 Tenant Credit Liability / CREDIT 1200 Accounts Receivable
        JournalEntry je = new JournalEntry();
        je.setBuildingId(inv.getBuildingId());
        je.setInvoiceId(inv.getId());
        je.setEventType("CREDIT_APPLIED");
        je.setExternalRef(inv.getReferenceCode() + "-CR");
        je.setDescription("Applied Account 2100 advance credit (" + apply + " VND) to " + inv.getReferenceCode() + " by " + actorEmail);
        je.addLine(LedgerService.ACC_TENANT_CREDIT, "Tenant Advance Credit Liability", apply, 0L);
        je.addLine(LedgerService.ACC_AR, "Accounts Receivable", 0L, apply);
        ledgerService.postBalanced(je);

        return saved;
    }

    /**
     * Applies an overdue late fee to an open invoice (DR 1200 AR / CR 4300 Late Fee Revenue)
     * and regenerates the dynamic VietQR with the updated balance due.
     */
    @Transactional
    public Invoice applyLateFee(UUID invoiceId, int daysOverdue, Long customFeeVnd, String actorEmail) {
        Invoice inv = invoiceRepo.findByIdForUpdate(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found"));
        if ("PAID".equals(inv.getStatus()) || "VOIDED".equals(inv.getStatus())) {
            throw new IllegalStateException("Cannot apply late fee to a " + inv.getStatus() + " invoice");
        }
        long fee = (customFeeVnd != null && customFeeVnd > 0)
                ? customFeeVnd
                : BillingEngine.computeLateFeeVnd(inv.getAmountDueVnd(), Math.max(1, daysOverdue));
        if (fee <= 0) {
            throw new IllegalArgumentException("Computed late fee must be positive");
        }

        inv.setLateFeeVnd(inv.getLateFeeVnd() + fee);
        inv.setTotalAmountVnd(inv.getTotalAmountVnd() + fee);

        Building building = buildingRepo.findById(inv.getBuildingId())
                .orElseThrow(() -> new IllegalArgumentException("Building not found"));
        inv.setVietqrPayload(VietQrGenerator.buildDynamicPayload(
                building.getBankBin(), building.getBankAccountNo(), inv.getAmountDueVnd(), inv.getReferenceCode()
        ));
        Invoice saved = invoiceRepo.save(inv);

        JournalEntry je = new JournalEntry();
        je.setBuildingId(inv.getBuildingId());
        je.setInvoiceId(inv.getId());
        je.setEventType("LATE_FEE_ASSESSED");
        je.setExternalRef(inv.getReferenceCode() + "-LF");
        je.setDescription("Overdue late fee (" + fee + " VND) assessed on " + inv.getReferenceCode());
        je.addLine(LedgerService.ACC_AR, "Accounts Receivable", fee, 0L);
        je.addLine(LedgerService.ACC_FEE_REVENUE, "Late Fee & Damage Recovery Revenue", 0L, fee);
        ledgerService.postBalanced(je);

        authService.recordAudit(actorEmail, "invoice.late_fee_applied", "invoice", inv.getReferenceCode(),
                "Assessed late fee " + fee + " VND");
        return saved;
    }

    /**
     * Immutable Invoice Void via Credit Memo Reversal Journal Entry (never deletes ledger history).
     * Only allowed on UNPAID invoices with zero paid/credit amount.
     */
    @Transactional
    public Invoice voidInvoice(UUID invoiceId, String reason, String actorEmail) {
        Invoice inv = invoiceRepo.findByIdForUpdate(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found"));
        if (!"UNPAID".equals(inv.getStatus()) || inv.getPaidAmountVnd() > 0L) {
            throw new IllegalStateException("Only UNPAID invoices with zero payments can be voided");
        }

        inv.setStatus("VOIDED");
        inv.setVoidedAt(Instant.now());
        inv.setVoidReason(reason != null && !reason.isBlank() ? reason.trim() : "Voided by landlord");
        Invoice saved = invoiceRepo.save(inv);

        // Roll back lease meters if this voided invoice was the latest reading
        leaseRepo.findByIdForUpdate(inv.getLeaseId()).ifPresent(lease -> {
            if (lease.getLastElecMeter() == inv.getPrevElecMeter() + inv.getElecKwh()
                    && lease.getLastWaterMeter() == inv.getPrevWaterMeter() + inv.getWaterM3()) {
                lease.setLastElecMeter(inv.getPrevElecMeter());
                lease.setLastWaterMeter(inv.getPrevWaterMeter());
                leaseRepo.save(lease);
            }
        });

        // Post exact offsetting Reversal Journal Entry: DR Revenue Accounts / CR Accounts Receivable (1200)
        JournalEntry je = new JournalEntry();
        je.setBuildingId(inv.getBuildingId());
        je.setInvoiceId(inv.getId());
        je.setEventType("INVOICE_VOIDED");
        je.setExternalRef(inv.getReferenceCode() + "-VOID");
        je.setDescription("Reversal credit memo for voided invoice " + inv.getReferenceCode() + ": " + inv.getVoidReason());
        if (inv.getRentAmountVnd() > 0) {
            je.addLine(LedgerService.ACC_RENT_REVENUE, "Rental Revenue", inv.getRentAmountVnd(), 0L);
        }
        long utilAndService = inv.getElecAmountVnd() + inv.getWaterAmountVnd() + inv.getServiceFeeVnd();
        if (utilAndService > 0) {
            je.addLine(LedgerService.ACC_UTILITY_REVENUE, "Utility & Service Revenue", utilAndService, 0L);
        }
        if (inv.getLateFeeVnd() > 0) {
            je.addLine(LedgerService.ACC_FEE_REVENUE, "Late Fee & Damage Recovery Revenue", inv.getLateFeeVnd(), 0L);
        }
        je.addLine(LedgerService.ACC_AR, "Accounts Receivable", 0L, inv.getTotalAmountVnd());
        ledgerService.postBalanced(je);

        authService.recordAudit(actorEmail, "invoice.voided", "invoice", inv.getReferenceCode(), inv.getVoidReason());
        return saved;
    }
}
