package dev.rentledger.service;

import dev.rentledger.entity.Building;
import dev.rentledger.entity.Invoice;
import dev.rentledger.entity.UnitLease;
import dev.rentledger.repo.BuildingRepository;
import dev.rentledger.repo.UnitLeaseRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class DemoSeeder implements ApplicationRunner {

    private final BuildingRepository buildingRepo;
    private final UnitLeaseRepository leaseRepo;
    private final BillingService billingService;
    private final ReconciliationService reconciliationService;
    private final boolean autoSeed;

    public DemoSeeder(
            BuildingRepository buildingRepo,
            UnitLeaseRepository leaseRepo,
            BillingService billingService,
            ReconciliationService reconciliationService,
            @Value("${rentledger.auto-seed:true}") boolean autoSeed
    ) {
        this.buildingRepo = buildingRepo;
        this.leaseRepo = leaseRepo;
        this.billingService = billingService;
        this.reconciliationService = reconciliationService;
        this.autoSeed = autoSeed;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!autoSeed || buildingRepo.count() > 0) {
            return;
        }

        Building b = new Building();
        b.setName("Sunrise Residence Hung Yen");
        b.setAddress("28 Nguyen Van Linh, Hung Yen");
        b.setBankBin("970422");
        b.setBankName("MB Bank");
        b.setBankAccountNo("0988123456789");
        b.setBankAccountName("CAO DINH LUONG");
        b.setUseEvnProgressive(true);
        b.setWaterPriceVnd(25_000L);
        b.setServiceFeePerPersonVnd(150_000L);
        Building savedBuilding = buildingRepo.save(b);

        record SeedRoom(String code, String tenant, int occ, long rent, int prevE, int newE, int prevW, int newW, int days, String payMode) {}
        var rooms = java.util.List.of(
                new SeedRoom("P101", "Nguyen Minh Quan", 2, 4_200_000L, 1200, 1465, 80, 89, 30, "FULL"),
                new SeedRoom("P102", "Tran Thi Huyen Trang", 1, 3_500_000L, 840, 960, 45, 50, 30, "FULL"),
                new SeedRoom("P201", "Le Hoang Nam", 2, 4_500_000L, 2110, 2450, 110, 121, 30, "PARTIAL"),
                new SeedRoom("P202", "Pham Tuan Kiet", 2, 4_500_000L, 950, 1280, 62, 71, 30, "UNPAID"),
                new SeedRoom("P301", "Do Quang Huy", 1, 3_800_000L, 500, 685, 30, 36, 18, "UNPAID"), // Mid-month move-in proration!
                new SeedRoom("P302", "Vu Thi Mai Anh", 2, 5_000_000L, 1600, 2030, 95, 108, 30, "UNPAID") // Reaches EVN Tier 6 (430 kWh)!
        );

        int txSeq = 1;
        for (SeedRoom r : rooms) {
            UnitLease lease = new UnitLease();
            lease.setBuildingId(savedBuilding.getId());
            lease.setUnitCode(r.code());
            lease.setTenantName(r.tenant());
            lease.setTenantPhone("098800010" + txSeq);
            lease.setOccupants(r.occ());
            lease.setMonthlyRentVnd(r.rent());
            lease.setLastElecMeter(r.prevE());
            lease.setLastWaterMeter(r.prevW());
            UnitLease savedLease = leaseRepo.save(lease);

            Invoice inv = billingService.issueMonthlyInvoice(new BillingService.IssueInvoiceRequest(
                    savedLease.getId(), "2026-12", r.days(), 30, r.newE(), r.newW()
            ));

            if ("FULL".equals(r.payMode())) {
                reconciliationService.reconcileBankTransfer(new ReconciliationService.BankWebhookPayload(
                        "FT202612SEED00" + txSeq,
                        "MB",
                        inv.getTotalAmountVnd(),
                        "MBVCB." + r.tenant().toUpperCase() + " thanh toan tien phong " + inv.getReferenceCode()
                ));
            } else if ("PARTIAL".equals(r.payMode())) {
                reconciliationService.reconcileBankTransfer(new ReconciliationService.BankWebhookPayload(
                        "FT202612SEED00" + txSeq,
                        "VCB",
                        2_500_000L,
                        "VCB.CHUYEN KHOAN DOT 1 " + inv.getReferenceCode()
                ));
            }
            txSeq++;
        }
    }
}
