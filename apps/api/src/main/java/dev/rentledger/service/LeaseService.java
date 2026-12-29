package dev.rentledger.service;

import dev.rentledger.domain.ElectricityQuota;
import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.entity.Building;
import dev.rentledger.entity.Invoice;
import dev.rentledger.entity.JournalEntry;
import dev.rentledger.entity.UnitLease;
import dev.rentledger.repo.BuildingRepository;
import dev.rentledger.repo.InvoiceRepository;
import dev.rentledger.repo.UnitLeaseRepository;
import dev.rentledger.security.AuthPrincipal;
import dev.rentledger.security.AuthService;
import dev.rentledger.security.OrganizationGuard;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

/**
 * Lease Onboarding & Security Deposit Liability (Account 2200) Move-Out Settlement Service.
 */
@Service
public class LeaseService {

    /** Without an electricity quota, as from earlier clients, it is a household. */
    public record CreateLeaseRequest(
            @NotNull UUID buildingId,
            @NotBlank @Size(max = 20) String unitCode,
            @NotBlank @Size(max = 120) String tenantName,
            @Size(max = 30) String tenantPhone,
            @Min(1) @Max(50) int occupants,
            @Positive @Max(1_000_000_000L) long monthlyRentVnd,
            @PositiveOrZero @Max(100_000_000_000L) long securityDepositVnd,
            @PositiveOrZero @Max(99_999_999) int initialElecMeter,
            @PositiveOrZero @Max(99_999_999) int initialWaterMeter,
            ElectricityQuota electricityQuota
    ) {}

    /** The whole contract as it should be. A missing number is refused and does not become 0, a missing quota stays as it is. */
    public record UpdateLeaseRequest(
            @NotBlank @Size(max = 120) String tenantName,
            @Size(max = 30) String tenantPhone,
            @NotNull @Min(1) @Max(50) Integer occupants,
            @NotNull @Positive @Max(1_000_000_000L) Long monthlyRentVnd,
            @NotNull @PositiveOrZero @Max(100_000_000_000L) Long securityDepositVnd,
            @NotNull @PositiveOrZero @Max(99_999_999) Integer lastElecMeter,
            @NotNull @PositiveOrZero @Max(99_999_999) Integer lastWaterMeter,
            @NotNull Long version,
            @Size(max = 500) String reason,
            ElectricityQuota electricityQuota
    ) {}

    public record DepositSettlementResult(
            UUID leaseId,
            String unitCode,
            long depositReleasedVnd,
            long creditReleasedVnd,
            long unpaidArDeductedVnd,
            long damageFeeDeductedVnd,
            long cashRefundedToTenantVnd,
            long remainingBalanceOwedByTenantVnd
    ) {}

    private final BuildingRepository buildingRepo;
    private final UnitLeaseRepository leaseRepo;
    private final InvoiceRepository invoiceRepo;
    private final LeaseLocks locks;
    private final LedgerService ledgerService;
    private final AuthService authService;
    private final OrganizationGuard guard;

    public LeaseService(
            BuildingRepository buildingRepo,
            UnitLeaseRepository leaseRepo,
            InvoiceRepository invoiceRepo,
            LeaseLocks locks,
            LedgerService ledgerService,
            AuthService authService,
            OrganizationGuard guard
    ) {
        this.buildingRepo = buildingRepo;
        this.leaseRepo = leaseRepo;
        this.invoiceRepo = invoiceRepo;
        this.locks = locks;
        this.ledgerService = ledgerService;
        this.authService = authService;
        this.guard = guard;
    }

    @Transactional
    public UnitLease createLease(CreateLeaseRequest req, AuthPrincipal actor) {
        guard.building(actor, req.buildingId());
        String unitCode = req.unitCode().trim().toUpperCase();
        if (leaseRepo.findByBuildingIdAndUnitCodeAndActiveTrue(req.buildingId(), unitCode).isPresent()) {
            throw new IllegalStateException(unitCode + " has an active lease. Settle it first");
        }

        UnitLease lease = new UnitLease();
        lease.setBuildingId(req.buildingId());
        lease.setUnitCode(unitCode);
        lease.setTenantName(req.tenantName().trim());
        lease.setTenantPhone(req.tenantPhone() != null ? req.tenantPhone().trim() : "");
        lease.setOccupants(req.occupants());
        lease.setMonthlyRentVnd(req.monthlyRentVnd());
        lease.setSecurityDepositVnd(req.securityDepositVnd());
        if (req.electricityQuota() != null) lease.setElectricityQuota(req.electricityQuota());
        lease.setLastElecMeter(req.initialElecMeter());
        lease.setLastWaterMeter(req.initialWaterMeter());
        lease.setActive(true);
        lease.setStatus("ACTIVE");
        UnitLease saved = leaseRepo.save(lease);

        if (saved.getSecurityDepositVnd() > 0L) {
            JournalEntry je = new JournalEntry();
            je.setBuildingId(saved.getBuildingId());
            je.setEventType("SECURITY_DEPOSIT_RECEIVED");
            je.setExternalRef("DEP-" + saved.getUnitCode());
            je.setDescription("Security deposit received for " + saved.getUnitCode() + " (" + saved.getTenantName() + ")");
            je.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", saved.getSecurityDepositVnd(), 0L);
            je.addLine(LedgerService.ACC_SECURITY_DEPOSIT, "Tenant Security Deposit Liability", 0L, saved.getSecurityDepositVnd());
            ledgerService.postBalanced(je);
        }

        if (!actor.isSystem()) {
            authService.recordAudit(actor, "lease.created", "lease", saved.getUnitCode(),
                    "Tenant " + saved.getTenantName() + " deposit=" + saved.getSecurityDepositVnd());
        }
        return saved;
    }

    /**
     * Rent and people count from the next invoice on, invoices that are out stay as they are. A deposit that changes is money
     * that changed hands, so it goes through the ledger. The meters are where the next invoice starts: a typing error, or a new meter.
     */
    @Transactional
    public UnitLease updateLease(UUID leaseId, UpdateLeaseRequest req, AuthPrincipal actor) {
        guard.lease(actor, leaseId);
        UnitLease lease = locks.lease(leaseId);
        if (!lease.isActive()) {
            throw new IllegalStateException("Lease " + lease.getUnitCode() + " is already settled");
        }
        if (req.version() != lease.getVersion()) {
            throw new IllegalStateException("Lease " + lease.getUnitCode() + " changed in the meantime, for example by a payment or a bill. Please open the form again");
        }
        long depositChange = req.securityDepositVnd() - lease.getSecurityDepositVnd();
        boolean metersChange = req.lastElecMeter() != lease.getLastElecMeter() || req.lastWaterMeter() != lease.getLastWaterMeter();
        String reason = req.reason() == null ? "" : req.reason().trim();
        if (reason.isEmpty() && (depositChange != 0 || metersChange)) {
            throw new IllegalArgumentException("reason is required to change the deposit or a meter");
        }

        String before = terms(lease);
        lease.setTenantName(req.tenantName().trim());
        lease.setTenantPhone(req.tenantPhone() != null ? req.tenantPhone().trim() : "");
        lease.setOccupants(req.occupants());
        lease.setMonthlyRentVnd(req.monthlyRentVnd());
        lease.setSecurityDepositVnd(req.securityDepositVnd());
        if (req.electricityQuota() != null) lease.setElectricityQuota(req.electricityQuota());
        lease.setLastElecMeter(req.lastElecMeter());
        lease.setLastWaterMeter(req.lastWaterMeter());

        if (depositChange != 0) {
            long amount = Math.abs(depositChange);
            boolean more = depositChange > 0;
            JournalEntry je = new JournalEntry();
            je.setBuildingId(lease.getBuildingId());
            je.setEventType("SECURITY_DEPOSIT_CHANGED");
            je.setExternalRef("DEP-" + lease.getUnitCode());
            je.setDescription("Security deposit of " + lease.getUnitCode() + (more ? " raised to " : " lowered to ") + req.securityDepositVnd() + " VND — " + reason);
            je.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", more ? amount : 0L, more ? 0L : amount);
            je.addLine(LedgerService.ACC_SECURITY_DEPOSIT, "Tenant Security Deposit Liability", more ? 0L : amount, more ? amount : 0L);
            ledgerService.postBalanced(je);
        }
        authService.recordAudit(actor, "lease.updated", "lease", lease.getUnitCode(),
                "From " + before + " to " + terms(lease) + (reason.isEmpty() ? "" : ": " + reason));
        return leaseRepo.saveAndFlush(lease);
    }

    private static String terms(UnitLease l) {
        return l.getTenantName() + ", " + l.getTenantPhone() + ", people=" + l.getOccupants() + ", electricity=" + l.getElectricityQuota() + ", rent=" + l.getMonthlyRentVnd()
                + ", deposit=" + l.getSecurityDepositVnd() + ", meters=" + l.getLastElecMeter() + "/" + l.getLastWaterMeter();
    }

    /**
     * Move-out settlement releasing Account 2200 Security Deposit + Account 2100 Tenant Credit:
     * Deducts all open invoice AR + optional damage fee, refunds any remaining cash from Account 1100,
     * and posts a single balanced double-entry journal entry.
     */
    @Transactional
    public DepositSettlementResult settleDeposit(UUID leaseId, long damageFeeVnd, String note, AuthPrincipal actor) {
        guard.lease(actor, leaseId);
        UnitLease lease = locks.lease(leaseId);
        if (!lease.isActive() || "SETTLED".equals(lease.getStatus())) {
            throw new IllegalStateException("Lease " + lease.getUnitCode() + " is already settled");
        }
        Building building = buildingRepo.findById(lease.getBuildingId()).orElseThrow();
        long safeDamage = damageFeeVnd;
        long deposit = lease.getSecurityDepositVnd();
        long credit = lease.getCreditBalanceVnd();
        long pool = deposit + credit;

        List<Invoice> openInvoices = locks.openInvoices(lease);
        long totalOpenAr = openInvoices.stream().mapToLong(Invoice::getAmountDueVnd).sum();

        long appliedToDamage = Math.min(pool, safeDamage);
        long remainingPoolAfterDamage = pool - appliedToDamage;
        long appliedToAr = Math.min(remainingPoolAfterDamage, totalOpenAr);
        long cashRefund = remainingPoolAfterDamage - appliedToAr;
        long unpaidDamageShortfall = safeDamage - appliedToDamage;
        long remainingArShortfall = totalOpenAr - appliedToAr;

        // Mark open invoices paid up to appliedToAr
        long arBudget = appliedToAr;
        for (Invoice inv : openInvoices) {
            if (arBudget <= 0) break;
            long due = inv.getAmountDueVnd();
            long pay = Math.min(due, arBudget);
            inv.addPayment(pay);
            inv.refreshQr(building);
            invoiceRepo.save(inv);
            arBudget -= pay;
        }

        // Damage that the deposit does not cover is a receivable like any other: with an invoice and a code to pay it
        Invoice shortfall = unpaidDamageShortfall > 0
                ? invoiceRepo.save(damageInvoice(lease, building, unpaidDamageShortfall))
                : null;

        if (pool > 0 || safeDamage > 0) {
            JournalEntry je = new JournalEntry();
            je.setBuildingId(lease.getBuildingId());
            je.setInvoiceId(shortfall != null ? shortfall.getId() : null);
            je.setEventType("DEPOSIT_SETTLEMENT");
            je.setExternalRef("SETTLE-" + lease.getUnitCode());
            je.setDescription("Move-out deposit settlement for " + lease.getUnitCode()
                    + (note != null && !note.isBlank() ? " — " + note.trim() : ""));
            if (deposit > 0) {
                je.addLine(LedgerService.ACC_SECURITY_DEPOSIT, "Tenant Security Deposit Liability", deposit, 0L);
            }
            if (credit > 0) {
                je.addLine(LedgerService.ACC_TENANT_CREDIT, "Tenant Advance Credit Liability", credit, 0L);
            }
            if (unpaidDamageShortfall > 0) {
                je.addLine(LedgerService.ACC_AR, "Accounts Receivable", unpaidDamageShortfall, 0L);
            }
            if (appliedToAr > 0) {
                je.addLine(LedgerService.ACC_AR, "Accounts Receivable", 0L, appliedToAr);
            }
            if (safeDamage > 0) {
                je.addLine(LedgerService.ACC_FEE_REVENUE, "Late Fee & Damage Recovery Revenue", 0L, safeDamage);
            }
            if (cashRefund > 0) {
                je.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", 0L, cashRefund);
            }
            ledgerService.postBalanced(je);
        }

        lease.setSecurityDepositVnd(0L);
        lease.setCreditBalanceVnd(0L);
        lease.setActive(false);
        lease.setStatus("SETTLED");
        lease.setSettledAt(Instant.now());
        leaseRepo.save(lease);

        authService.recordAudit(actor, "lease.deposit_settled", "lease", lease.getUnitCode(),
                "Released deposit=" + deposit + ", deducted AR=" + appliedToAr + ", damage=" + safeDamage + ", refund=" + cashRefund);

        return new DepositSettlementResult(
                lease.getId(),
                lease.getUnitCode(),
                deposit,
                credit,
                appliedToAr,
                safeDamage,
                cashRefund,
                unpaidDamageShortfall + remainingArShortfall
        );
    }

    /** Pays credit out in cash, usually money that arrived after the settlement. */
    @Transactional
    public UnitLease repayCredit(UUID leaseId, long amountVnd, String note, AuthPrincipal actor) {
        guard.lease(actor, leaseId);
        UnitLease lease = locks.lease(leaseId);
        if (amountVnd > lease.getCreditBalanceVnd()) {
            throw new IllegalStateException(lease.getUnitCode() + " has a credit of " + lease.getCreditBalanceVnd() + " VND, not " + amountVnd);
        }
        lease.setCreditBalanceVnd(lease.getCreditBalanceVnd() - amountVnd);

        JournalEntry je = new JournalEntry();
        je.setBuildingId(lease.getBuildingId());
        je.setEventType("CREDIT_REPAID");
        je.setExternalRef("REPAY-" + lease.getUnitCode());
        je.setDescription("Credit paid back to " + lease.getTenantName() + " (" + lease.getUnitCode() + ")"
                + (note != null && !note.isBlank() ? " — " + note.trim() : ""));
        je.addLine(LedgerService.ACC_TENANT_CREDIT, "Tenant Advance Credit Liability", amountVnd, 0L);
        je.addLine(LedgerService.ACC_CASH, "Bank Operating Cash", 0L, amountVnd);
        ledgerService.postBalanced(je);

        authService.recordAudit(actor, "lease.credit_repaid", "lease", lease.getUnitCode(),
                "Paid back " + amountVnd + " VND, credit left=" + lease.getCreditBalanceVnd());
        return leaseRepo.save(lease);
    }

    private static Invoice damageInvoice(UnitLease lease, Building building, long amountVnd) {
        LocalDate today = LocalDate.now(Invoice.HOUSE_TIME);
        YearMonth month = YearMonth.from(today);
        Invoice inv = new Invoice();
        inv.setKind("SETTLEMENT");
        inv.setBuildingId(lease.getBuildingId());
        inv.setLeaseId(lease.getId());
        inv.setUnitCode(lease.getUnitCode());
        inv.setTenantName(lease.getTenantName());
        inv.setBillingPeriod(month.toString());
        inv.setReferenceCode(VietQrGenerator.newReferenceCode(month.toString(), lease.getUnitCode()));
        inv.setDaysOccupied(0);
        inv.setDaysInMonth(month.lengthOfMonth());
        inv.setPrevElecMeter(lease.getLastElecMeter());
        inv.setPrevWaterMeter(lease.getLastWaterMeter());
        inv.setLateFeeVnd(amountVnd);
        inv.setTotalAmountVnd(amountVnd);
        inv.setDueDate(today.plusDays(building.getPaymentTermDays()));
        inv.refreshQr(building);
        return inv;
    }
}
