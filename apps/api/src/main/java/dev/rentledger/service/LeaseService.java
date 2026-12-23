package dev.rentledger.service;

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
import java.util.List;
import java.util.UUID;

/**
 * Lease Onboarding & Security Deposit Liability (Account 2200) Move-Out Settlement Service.
 */
@Service
public class LeaseService {

    public record CreateLeaseRequest(
            UUID buildingId,
            String unitCode,
            String tenantName,
            String tenantPhone,
            int occupants,
            long monthlyRentVnd,
            long securityDepositVnd,
            int initialElecMeter,
            int initialWaterMeter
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
    private final LedgerService ledgerService;
    private final AuthService authService;

    public LeaseService(
            BuildingRepository buildingRepo,
            UnitLeaseRepository leaseRepo,
            InvoiceRepository invoiceRepo,
            LedgerService ledgerService,
            AuthService authService
    ) {
        this.buildingRepo = buildingRepo;
        this.leaseRepo = leaseRepo;
        this.invoiceRepo = invoiceRepo;
        this.ledgerService = ledgerService;
        this.authService = authService;
    }

    @Transactional
    public UnitLease createLease(CreateLeaseRequest req, String actorEmail) {
        if (req.buildingId() == null || buildingRepo.findById(req.buildingId()).isEmpty()) {
            throw new IllegalArgumentException("Building not found");
        }
        if (req.unitCode() == null || req.unitCode().isBlank() || req.tenantName() == null || req.tenantName().isBlank()) {
            throw new IllegalArgumentException("unitCode and tenantName are required");
        }
        if (req.monthlyRentVnd() <= 0) {
            throw new IllegalArgumentException("monthlyRentVnd must be positive");
        }

        UnitLease lease = new UnitLease();
        lease.setBuildingId(req.buildingId());
        lease.setUnitCode(req.unitCode().trim().toUpperCase());
        lease.setTenantName(req.tenantName().trim());
        lease.setTenantPhone(req.tenantPhone() != null ? req.tenantPhone().trim() : "");
        lease.setOccupants(Math.max(1, req.occupants()));
        lease.setMonthlyRentVnd(req.monthlyRentVnd());
        lease.setSecurityDepositVnd(Math.max(0L, req.securityDepositVnd()));
        lease.setLastElecMeter(Math.max(0, req.initialElecMeter()));
        lease.setLastWaterMeter(Math.max(0, req.initialWaterMeter()));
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

        if (!"system".equals(actorEmail)) {
            authService.recordAudit(actorEmail, "lease.created", "lease", saved.getUnitCode(),
                    "Tenant " + saved.getTenantName() + " deposit=" + saved.getSecurityDepositVnd());
        }
        return saved;
    }

    /**
     * Move-out settlement releasing Account 2200 Security Deposit + Account 2100 Tenant Credit:
     * Deducts all open invoice AR + optional damage fee, refunds any remaining cash from Account 1100,
     * and posts a single balanced double-entry journal entry.
     */
    @Transactional
    public DepositSettlementResult settleDeposit(UUID leaseId, long damageFeeVnd, String note, String actorEmail) {
        UnitLease lease = leaseRepo.findByIdForUpdate(leaseId)
                .orElseThrow(() -> new IllegalArgumentException("Lease not found"));
        if (!lease.isActive() || "SETTLED".equals(lease.getStatus())) {
            throw new IllegalStateException("Lease " + lease.getUnitCode() + " is already settled");
        }
        long safeDamage = Math.max(0L, damageFeeVnd);
        long deposit = lease.getSecurityDepositVnd();
        long credit = lease.getCreditBalanceVnd();
        long pool = deposit + credit;

        List<Invoice> openInvoices = invoiceRepo.findByLeaseIdAndStatusIn(
                lease.getId(), List.of("UNPAID", "PARTIALLY_PAID")
        );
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
            inv.setPaidAmountVnd(inv.getPaidAmountVnd() + pay);
            if (inv.getAmountDueVnd() == 0L) {
                inv.setStatus("PAID");
                inv.setPaidAt(Instant.now());
            } else {
                inv.setStatus("PARTIALLY_PAID");
            }
            invoiceRepo.save(inv);
            arBudget -= pay;
        }

        if (pool > 0 || safeDamage > 0) {
            JournalEntry je = new JournalEntry();
            je.setBuildingId(lease.getBuildingId());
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

        authService.recordAudit(actorEmail, "lease.deposit_settled", "lease", lease.getUnitCode(),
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
}
