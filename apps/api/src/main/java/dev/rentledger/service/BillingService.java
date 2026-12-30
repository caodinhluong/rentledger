package dev.rentledger.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rentledger.domain.BillingEngine;
import dev.rentledger.domain.ElectricityPricing;
import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.entity.Building;
import dev.rentledger.entity.Invoice;
import dev.rentledger.entity.JournalEntry;
import dev.rentledger.entity.UnitLease;
import dev.rentledger.repo.BuildingRepository;
import dev.rentledger.repo.InvoiceRepository;
import dev.rentledger.repo.SurplusPaymentRepository;
import dev.rentledger.repo.UnitLeaseRepository;
import dev.rentledger.security.AuthPrincipal;
import dev.rentledger.security.AuthService;
import dev.rentledger.security.OrganizationGuard;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@Service
public class BillingService {

    private final BuildingRepository buildingRepo;
    private final UnitLeaseRepository leaseRepo;
    private final InvoiceRepository invoiceRepo;
    private final LeaseLocks locks;
    private final LedgerService ledgerService;
    private final AuthService authService;
    private final OrganizationGuard guard;
    private final ObjectMapper objectMapper;
    private final ElectricityTariffs tariffs;
    private final TenantCredit tenantCredit;
    private final SurplusPaymentRepository surplusRepo;

    public BillingService(
            BuildingRepository buildingRepo,
            UnitLeaseRepository leaseRepo,
            InvoiceRepository invoiceRepo,
            LeaseLocks locks,
            LedgerService ledgerService,
            AuthService authService,
            ObjectMapper objectMapper,
            OrganizationGuard guard,
            ElectricityTariffs tariffs,
            TenantCredit tenantCredit,
            SurplusPaymentRepository surplusRepo
    ) {
        this.buildingRepo = buildingRepo;
        this.leaseRepo = leaseRepo;
        this.invoiceRepo = invoiceRepo;
        this.locks = locks;
        this.ledgerService = ledgerService;
        this.authService = authService;
        this.guard = guard;
        this.objectMapper = objectMapper;
        this.tariffs = tariffs;
        this.tenantCredit = tenantCredit;
        this.surplusRepo = surplusRepo;
    }

    public static final String PERIOD = "20\\d{2}-(0[1-9]|1[0-2])";
    public static final String PERIOD_MESSAGE = "must be a month like 2026-12";
    private static final int MAX_METER = 99_999_999;

    /**
     * Without daysOccupied the whole month is billed. daysInMonth comes from the calendar;
     * earlier clients send it, so a wrong one is refused instead of being ignored.
     */
    public record IssueInvoiceRequest(
            @NotNull UUID leaseId,
            @NotNull @Pattern(regexp = PERIOD, message = PERIOD_MESSAGE) String billingPeriod,
            @Min(1) @Max(31) Integer daysOccupied,
            Integer daysInMonth,
            @NotNull @PositiveOrZero @Max(MAX_METER) Integer newElecMeter,
            @NotNull @PositiveOrZero @Max(MAX_METER) Integer newWaterMeter,
            Boolean autoApplyCredit
    ) {}

    public record BatchBillEntry(
            @NotNull UUID leaseId,
            @Min(1) @Max(31) Integer daysOccupied,
            @NotNull @PositiveOrZero @Max(MAX_METER) Integer newElecMeter,
            @NotNull @PositiveOrZero @Max(MAX_METER) Integer newWaterMeter
    ) {}

    public record BatchBillRequest(
            @NotNull @Pattern(regexp = PERIOD, message = PERIOD_MESSAGE) String billingPeriod,
            Integer daysInMonth,
            Boolean autoApplyCredit,
            @NotEmpty @Size(max = 500) List<@NotNull @Valid BatchBillEntry> entries
    ) {}

    @Transactional
    public Invoice issueMonthlyInvoice(IssueInvoiceRequest req, AuthPrincipal actor) {
        guard.lease(actor, req.leaseId());
        UnitLease lease = locks.lease(req.leaseId());
        if (!lease.isActive()) {
            throw new IllegalArgumentException("Cannot bill an inactive/settled lease (" + lease.getUnitCode() + ")");
        }
        Building building = buildingRepo.findByIdForShare(lease.getBuildingId())
                .orElseThrow(() -> new IllegalArgumentException("Building not found"));

        if (invoiceRepo.existsByLeaseIdAndBillingPeriodAndKindAndStatusNot(lease.getId(), req.billingPeriod(), "MONTHLY", "VOIDED")) {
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
        YearMonth month = YearMonth.parse(req.billingPeriod());
        int daysInMonth = month.lengthOfMonth();
        int daysOccupied = req.daysOccupied() != null ? req.daysOccupied() : daysInMonth;
        if (daysOccupied > daysInMonth || (req.daysInMonth() != null && req.daysInMonth() != daysInMonth)) {
            throw new IllegalArgumentException(req.billingPeriod() + " has " + daysInMonth + " days");
        }

        ElectricityPricing.Bill electricity;
        if (building.isUseEvnProgressive()) {
            // ponytail: part of a month is its last days if the tenant has no bill for an earlier month, and its first days if there is one. It only
            // matters when a price changes inside that month; asking for the dates instead of a number of days would settle it.
            boolean movedIn = !invoiceRepo.existsByLeaseIdAndKindAndStatusNotAndBillingPeriodLessThan(
                    lease.getId(), "MONTHLY", "VOIDED", req.billingPeriod());
            LocalDate first = month.atDay(movedIn ? daysInMonth - daysOccupied + 1 : 1);
            electricity = tariffs.price(first, first.plusDays(daysOccupied - 1), elecKwh, lease.getElectricityQuota(), lease.getOccupants());
        } else {
            electricity = ElectricityPricing.flat(elecKwh, building.getFlatElecPriceVnd());
        }

        BillingEngine.InvoiceCalculation calc = BillingEngine.calculateMonthlyBill(
                lease.getMonthlyRentVnd(),
                daysOccupied,
                daysInMonth,
                electricity,
                waterM3,
                building.getWaterPriceVnd(),
                lease.getOccupants(),
                building.getServiceFeePerPersonVnd()
        );

        String refCode = VietQrGenerator.newReferenceCode(req.billingPeriod(), lease.getUnitCode());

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
        inv.setElecKwh(electricity.kwh());
        inv.setElecAmountVnd(electricity.totalVnd());
        inv.setElecVatPercent(electricity.vatPercent());
        inv.setElecVatVnd(electricity.vatVnd());
        try {
            inv.setElecBreakdownJson(objectMapper.writeValueAsString(electricity.lines()));
        } catch (Exception e) {
            inv.setElecBreakdownJson("[]");
        }
        inv.setWaterM3(calc.waterM3());
        inv.setWaterAmountVnd(calc.waterTotalVnd());
        inv.setServiceFeeVnd(calc.serviceFeeVnd());
        inv.setTotalAmountVnd(calc.totalVnd());
        inv.setPaidAmountVnd(0L);
        inv.setStatus("UNPAID");
        inv.setDueDate(LocalDate.now(Invoice.HOUSE_TIME).plusDays(building.getPaymentTermDays()));
        inv.refreshQr(building);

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
        long utilityAndService = electricity.totalVnd() + calc.waterTotalVnd() + calc.serviceFeeVnd();
        if (utilityAndService > 0) {
            je.addLine(LedgerService.ACC_UTILITY_REVENUE, "Utility & Service Revenue", 0L, utilityAndService);
        }
        ledgerService.postBalanced(je);

        // Auto-apply any Tenant Advance Credit Liability (Account 2100) cleanly!
        boolean shouldAutoApply = req.autoApplyCredit() == null || req.autoApplyCredit();
        if (shouldAutoApply && lease.getCreditBalanceVnd() > 0L) {
            saved = applyCreditInternal(saved, lease, building, actor);
        }

        if (!actor.isSystem()) {
            authService.recordAudit(actor, "invoice.issued", "invoice", saved.getReferenceCode(),
                    "Unit " + saved.getUnitCode() + " total=" + saved.getTotalAmountVnd() + " creditApplied=" + saved.getCreditAppliedVnd());
        }
        return saved;
    }

    @Transactional
    public List<Invoice> batchIssueInvoices(UUID buildingId, BatchBillRequest req, AuthPrincipal actor) {
        guard.building(actor, buildingId);
        // Always in the same order, so that two batches do not wait for each other.
        List<BatchBillEntry> entries = req.entries().stream().sorted(Comparator.comparing(BatchBillEntry::leaseId)).toList();
        List<Invoice> issued = new ArrayList<>();
        for (BatchBillEntry entry : entries) {
            Invoice inv = issueMonthlyInvoice(
                    new IssueInvoiceRequest(
                            entry.leaseId(),
                            req.billingPeriod(),
                            entry.daysOccupied(),
                            req.daysInMonth(),
                            entry.newElecMeter(),
                            entry.newWaterMeter(),
                            req.autoApplyCredit()
                    ),
                    actor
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
    public Invoice applyTenantCredit(UUID invoiceId, AuthPrincipal actor) {
        guard.invoice(actor, invoiceId);
        LeaseLocks.Locked locked = locks.invoice(invoiceId);
        Invoice inv = locked.invoice();
        UnitLease lease = locked.lease();
        if (!inv.isOpen()) {
            throw new IllegalStateException("Invoice " + inv.getReferenceCode() + " cannot accept credit (" + inv.getStatus() + ")");
        }
        if (lease.getCreditBalanceVnd() <= 0L) {
            throw new IllegalStateException("Tenant " + lease.getUnitCode() + " has no available Account 2100 credit balance");
        }
        Building building = buildingRepo.findById(inv.getBuildingId())
                .orElseThrow(() -> new IllegalArgumentException("Building not found"));

        Invoice updated = applyCreditInternal(inv, lease, building, actor);
        authService.recordAudit(actor, "invoice.credit_applied", "invoice", updated.getReferenceCode(),
                "Applied Account 2100 credit; new remaining due=" + updated.getAmountDueVnd());
        return updated;
    }

    /** The way out when credit paid an invoice that is wrong: only an invoice without payments can be voided. */
    @Transactional
    public Invoice releaseTenantCredit(UUID invoiceId, AuthPrincipal actor) {
        guard.invoice(actor, invoiceId);
        LeaseLocks.Locked locked = locks.invoice(invoiceId);
        Invoice inv = locked.invoice();
        long credit = inv.getCreditAppliedVnd();
        if (credit == 0L) {
            throw new IllegalStateException("No credit has paid invoice " + inv.getReferenceCode());
        }
        Building building = buildingRepo.findById(inv.getBuildingId()).orElseThrow();
        surplusRepo.deleteAll(surplusRepo.findByInvoiceId(invoiceId));
        Invoice updated = tenantCredit.takeBack(inv, locked.lease(), building, credit,
                "Credit (" + credit + " VND) taken back from " + inv.getReferenceCode() + " by " + actor.email());
        authService.recordAudit(actor, "invoice.credit_released", "invoice", inv.getReferenceCode(),
                "Took back " + credit + " VND; remaining due=" + updated.getAmountDueVnd());
        return updated;
    }

    private Invoice applyCreditInternal(Invoice inv, UnitLease lease, Building building, AuthPrincipal actor) {
        long due = inv.getAmountDueVnd();
        long apply = Math.min(due, lease.getCreditBalanceVnd());
        if (apply <= 0L) return inv;

        return tenantCredit.pay(inv, lease, building, apply,
                "Applied Account 2100 advance credit (" + apply + " VND) to " + inv.getReferenceCode() + " by " + actor.email());
    }

    /**
     * Applies an overdue late fee to an open invoice (DR 1200 AR / CR 4300 Late Fee Revenue)
     * and regenerates the dynamic VietQR with the updated balance due.
     * Without an amount it is the fee for the days since the due date, less what was charged before.
     * Another amount is possible up to the most that the rule ever allows for this debt.
     */
    @Transactional
    public Invoice applyLateFee(UUID invoiceId, Long customFeeVnd, AuthPrincipal actor) {
        guard.invoice(actor, invoiceId);
        Invoice inv = locks.invoice(invoiceId).invoice();
        if (!inv.isOpen()) {
            throw new IllegalStateException("Cannot apply late fee to a " + inv.getStatus() + " invoice");
        }
        int days = inv.getDaysOverdue();
        if (days == 0) {
            throw new IllegalStateException("Invoice " + inv.getReferenceCode() + " is due on " + inv.getDueDate() + " and not late yet");
        }
        long most = inv.lateFeeUpTo(BillingEngine.LATE_FEE_MAX_DAYS);
        long fee = customFeeVnd != null ? customFeeVnd : inv.getLateFeeChargeableVnd();
        if (fee == 0L || most == 0L) {
            throw new IllegalStateException("No further late fee on " + inv.getReferenceCode() + " today, " + inv.getLateFeeVnd() + " VND are charged already");
        }
        if (fee > most) {
            throw new IllegalArgumentException("At most " + most + " VND can still be charged as a late fee on " + inv.getReferenceCode());
        }

        inv.setLateFeeVnd(inv.getLateFeeVnd() + fee);
        inv.setTotalAmountVnd(inv.getTotalAmountVnd() + fee);

        Building building = buildingRepo.findById(inv.getBuildingId())
                .orElseThrow(() -> new IllegalArgumentException("Building not found"));
        inv.refreshQr(building);
        Invoice saved = invoiceRepo.save(inv);

        JournalEntry je = new JournalEntry();
        je.setBuildingId(inv.getBuildingId());
        je.setInvoiceId(inv.getId());
        je.setEventType("LATE_FEE_ASSESSED");
        je.setExternalRef(inv.getReferenceCode() + "-LF");
        je.setDescription("Late fee (" + fee + " VND, " + days + " days overdue) assessed on " + inv.getReferenceCode());
        je.addLine(LedgerService.ACC_AR, "Accounts Receivable", fee, 0L);
        je.addLine(LedgerService.ACC_FEE_REVENUE, "Late Fee & Damage Recovery Revenue", 0L, fee);
        ledgerService.postBalanced(je);

        authService.recordAudit(actor, "invoice.late_fee_applied", "invoice", inv.getReferenceCode(),
                "Assessed late fee " + fee + " VND after " + days + " days");
        return saved;
    }

    /**
     * Immutable Invoice Void via Credit Memo Reversal Journal Entry (never deletes ledger history).
     * Only allowed on UNPAID invoices with zero paid/credit amount.
     */
    @Transactional
    public Invoice voidInvoice(UUID invoiceId, String reason, AuthPrincipal actor) {
        guard.invoice(actor, invoiceId);
        LeaseLocks.Locked locked = locks.invoice(invoiceId);
        Invoice inv = locked.invoice();
        UnitLease lease = locked.lease();
        if (!"UNPAID".equals(inv.getStatus()) || inv.getPaidAmountVnd() > 0L) {
            throw new IllegalStateException("Only UNPAID invoices with zero payments can be voided");
        }
        int elecAfter = inv.getPrevElecMeter() + inv.getElecKwh();
        int waterAfter = inv.getPrevWaterMeter() + inv.getWaterM3();
        boolean lastReading = lease.getLastElecMeter() == elecAfter && lease.getLastWaterMeter() == waterAfter;
        // Somebody changed the meters since. Which reading the next bill has to start from is not for us to guess
        if (!lastReading && lease.isActive() && "MONTHLY".equals(inv.getKind())
                && !invoiceRepo.existsByLeaseIdAndKindAndStatusNotAndIssuedAtAfter(lease.getId(), "MONTHLY", "VOIDED", inv.getIssuedAt())) {
            throw new IllegalStateException("The meters of " + lease.getUnitCode() + " were changed after this bill. Set them back to "
                    + elecAfter + " kWh and " + waterAfter + " m³, void the bill, and then correct them");
        }

        inv.setStatus("VOIDED");
        inv.setVoidedAt(Instant.now());
        inv.setVoidReason(reason != null && !reason.isBlank() ? reason.trim() : "Voided by landlord");
        Invoice saved = invoiceRepo.save(inv);

        // Roll back lease meters if this voided invoice was the latest reading
        if (lastReading) {
            lease.setLastElecMeter(inv.getPrevElecMeter());
            lease.setLastWaterMeter(inv.getPrevWaterMeter());
            leaseRepo.save(lease);
        }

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

        authService.recordAudit(actor, "invoice.voided", "invoice", inv.getReferenceCode(), inv.getVoidReason());
        return saved;
    }
}
