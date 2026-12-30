package dev.rentledger.service;

import dev.rentledger.domain.ElectricityQuota;
import dev.rentledger.entity.Building;
import dev.rentledger.entity.Invoice;
import dev.rentledger.entity.UnitLease;
import dev.rentledger.repo.BuildingRepository;
import dev.rentledger.repo.InvoiceRepository;
import dev.rentledger.repo.UnitLeaseRepository;
import dev.rentledger.security.AuthPrincipal;
import dev.rentledger.security.AuthService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** Sample data and accounts with public passwords. */
@Component
@ConditionalOnProperty(name = "rentledger.demo", havingValue = "true")
public class DemoSeeder implements ApplicationRunner {

    private final BuildingRepository buildingRepo;
    private final BankAccounts accounts;
    private final LeaseService leaseService;
    private final BillingService billingService;
    private final ReconciliationService reconciliationService;
    private final AuthService authService;
    private final UnitLeaseRepository leaseRepo;
    private final InvoiceRepository invoiceRepo;

    public DemoSeeder(
            BuildingRepository buildingRepo,
            BankAccounts accounts,
            LeaseService leaseService,
            BillingService billingService,
            ReconciliationService reconciliationService,
            AuthService authService,
            UnitLeaseRepository leaseRepo,
            InvoiceRepository invoiceRepo
    ) {
        this.buildingRepo = buildingRepo;
        this.accounts = accounts;
        this.leaseService = leaseService;
        this.billingService = billingService;
        this.reconciliationService = reconciliationService;
        this.authService = authService;
        this.leaseRepo = leaseRepo;
        this.invoiceRepo = invoiceRepo;
    }

    @Override
    public void run(ApplicationArguments args) {
        UUID organization = authService.seedDemoUsers();
        if (buildingRepo.findByOrganizationIdOrderByCreatedAtAsc(organization).isEmpty()) {
            seedBuilding(AuthPrincipal.system(organization));
        }
        buildingRepo.findByOrganizationIdOrderByCreatedAtAsc(organization).stream()
                .flatMap(b -> leaseRepo.findByBuildingIdAndUnitCodeAndActiveTrue(b.getId(), "P302").stream())
                .findFirst()
                .ifPresent(lease -> authService.assignDemoTenant(lease.getId()));
    }

    private void seedBuilding(AuthPrincipal system) {
        Building b = new Building();
        b.setOrganizationId(system.organizationId());
        b.setName("Sunrise Residence Hung Yen");
        b.setAddress("28 Nguyen Van Linh, Hung Yen");
        b.setBankBin("970422");
        b.setBankName("MB Bank");
        b.setBankAccountNo("0988123456789");
        b.setBankAccountName("CAO DINH LUONG");
        b.setUseEvnProgressive(true);
        b.setWaterPriceVnd(25_000L);
        b.setServiceFeePerPersonVnd(150_000L);
        accounts.claim(b.getBankAccountNo(), system.organizationId());
        Building savedBuilding = buildingRepo.save(b);

        record SeedRoom(String code, String tenant, int occ, long rent, long deposit, int prevE, int newE, int prevW, int newW, Integer days, String payMode) {}
        var rooms = java.util.List.of(
                new SeedRoom("P101", "Nguyen Minh Quan", 2, 4_200_000L, 4_200_000L, 1200, 1465, 80, 89, null, "FULL"),
                new SeedRoom("P102", "Tran Thi Huyen Trang", 1, 3_500_000L, 3_500_000L, 840, 960, 45, 50, null, "FULL"),
                new SeedRoom("P201", "Le Hoang Nam", 2, 4_500_000L, 4_500_000L, 2110, 2450, 110, 121, null, "PARTIAL"),
                new SeedRoom("P202", "Pham Tuan Kiet", 2, 4_500_000L, 4_500_000L, 950, 1280, 62, 71, null, "UNPAID"),
                new SeedRoom("P301", "Do Quang Huy", 1, 3_800_000L, 3_800_000L, 500, 685, 30, 36, 18, "UNPAID"),
                new SeedRoom("P302", "Vu Thi Mai Anh", 2, 5_000_000L, 5_000_000L, 1600, 2030, 95, 108, null, "UNPAID")
        );

        int txSeq = 1;
        for (SeedRoom r : rooms) {
            UnitLease savedLease = leaseService.createLease(new LeaseService.CreateLeaseRequest(
                    savedBuilding.getId(),
                    r.code(),
                    r.tenant(),
                    "098800010" + txSeq,
                    r.occ(),
                    r.rent(),
                    r.deposit(),
                    r.prevE(),
                    r.prevW(),
                    r.occ() == 1 ? ElectricityQuota.PER_PERSON : ElectricityQuota.HOUSEHOLD
            ), system);

            Invoice inv = billingService.issueMonthlyInvoice(new BillingService.IssueInvoiceRequest(
                    savedLease.getId(), "2026-12", r.days(), null, r.newE(), r.newW(), true
            ), system);

            if ("P202".equals(r.code())) { // one that is late, to show the late fee
                inv.setIssuedAt(Instant.now().minus(10, ChronoUnit.DAYS));
                inv.setDueDate(LocalDate.now(Invoice.HOUSE_TIME).minusDays(5));
                invoiceRepo.save(inv);
            }
            if ("FULL".equals(r.payMode())) {
                reconciliationService.reconcileBankTransfer(new ReconciliationService.BankWebhookPayload(
                        "FT202612SEED00" + txSeq,
                        "MB",
                        inv.getTotalAmountVnd(),
                        "MBVCB." + r.tenant().toUpperCase() + " thanh toan tien phong " + inv.getReferenceCode(),
                        null
                ));
            } else if ("PARTIAL".equals(r.payMode())) {
                reconciliationService.reconcileBankTransfer(new ReconciliationService.BankWebhookPayload(
                        "FT202612SEED00" + txSeq,
                        "VCB",
                        2_500_000L,
                        "VCB.CHUYEN KHOAN DOT 1 " + inv.getReferenceCode(),
                        null
                ));
            }
            txSeq++;
        }

        // Seed 1 realistic UNMATCHED bank transfer (tenant forgot RL reference code) for Reconciliation Queue demo!
        reconciliationService.reconcileBankTransfer(new ReconciliationService.BankWebhookPayload(
                "FT202612UNMATCHED01",
                "TCB",
                1_200_000L,
                "TCB EM KIET CHUYEN TIEN PHONG 202 THANG 12",
                null
        ));
    }
}
