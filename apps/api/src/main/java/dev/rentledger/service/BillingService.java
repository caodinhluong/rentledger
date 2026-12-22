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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class BillingService {

    private final BuildingRepository buildingRepo;
    private final UnitLeaseRepository leaseRepo;
    private final InvoiceRepository invoiceRepo;
    private final LedgerService ledgerService;
    private final ObjectMapper objectMapper;

    public BillingService(
            BuildingRepository buildingRepo,
            UnitLeaseRepository leaseRepo,
            InvoiceRepository invoiceRepo,
            LedgerService ledgerService,
            ObjectMapper objectMapper
    ) {
        this.buildingRepo = buildingRepo;
        this.leaseRepo = leaseRepo;
        this.invoiceRepo = invoiceRepo;
        this.ledgerService = ledgerService;
        this.objectMapper = objectMapper;
    }

    public record IssueInvoiceRequest(
            UUID leaseId,
            String billingPeriod, // e.g. 2026-12
            int daysOccupied,
            int daysInMonth,
            int newElecMeter,
            int newWaterMeter
    ) {}

    @Transactional
    public Invoice issueMonthlyInvoice(IssueInvoiceRequest req) {
        UnitLease lease = leaseRepo.findById(req.leaseId())
                .orElseThrow(() -> new IllegalArgumentException("Lease not found: " + req.leaseId()));
        Building building = buildingRepo.findById(lease.getBuildingId())
                .orElseThrow(() -> new IllegalArgumentException("Building not found"));

        if (req.newElecMeter() < lease.getLastElecMeter()) {
            throw new IllegalArgumentException("New electricity meter reading cannot be below previous reading (" + lease.getLastElecMeter() + ")");
        }
        if (req.newWaterMeter() < lease.getLastWaterMeter()) {
            throw new IllegalArgumentException("New water meter reading cannot be below previous reading (" + lease.getLastWaterMeter() + ")");
        }

        int elecKwh = req.newElecMeter() - lease.getLastElecMeter();
        int waterM3 = req.newWaterMeter() - lease.getLastWaterMeter();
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

        // Post balanced Double-Entry Journal: DEBIT Accounts Receivable / CREDIT Rent + Utility Revenue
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

        return saved;
    }
}
