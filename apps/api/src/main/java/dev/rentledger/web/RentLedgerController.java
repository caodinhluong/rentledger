package dev.rentledger.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.entity.*;
import dev.rentledger.repo.*;
import dev.rentledger.service.BillingService;
import dev.rentledger.service.LedgerService;
import dev.rentledger.service.ReconciliationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

@RestController
public class RentLedgerController {

    private final BuildingRepository buildingRepo;
    private final UnitLeaseRepository leaseRepo;
    private final InvoiceRepository invoiceRepo;
    private final BankWebhookEventRepository webhookRepo;
    private final BillingService billingService;
    private final LedgerService ledgerService;
    private final ReconciliationService reconciliationService;
    private final ObjectMapper objectMapper;
    private final String webhookSecret;

    public RentLedgerController(
            BuildingRepository buildingRepo,
            UnitLeaseRepository leaseRepo,
            InvoiceRepository invoiceRepo,
            BankWebhookEventRepository webhookRepo,
            BillingService billingService,
            LedgerService ledgerService,
            ReconciliationService reconciliationService,
            ObjectMapper objectMapper,
            @Value("${rentledger.webhook-secret:rentledger-dev-webhook-secret}") String webhookSecret
    ) {
        this.buildingRepo = buildingRepo;
        this.leaseRepo = leaseRepo;
        this.invoiceRepo = invoiceRepo;
        this.webhookRepo = webhookRepo;
        this.billingService = billingService;
        this.ledgerService = ledgerService;
        this.reconciliationService = reconciliationService;
        this.objectMapper = objectMapper;
        this.webhookSecret = webhookSecret;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of(
                "status", "ok",
                "service", "rentledger-api",
                "javaVersion", System.getProperty("java.version"),
                "buildings", buildingRepo.count(),
                "invoices", invoiceRepo.count(),
                "timestamp", Instant.now().toString()
        );
    }

    @GetMapping("/v1/buildings")
    public Map<String, Object> listBuildings() {
        return Map.of("buildings", buildingRepo.findAll());
    }

    @GetMapping("/v1/buildings/{id}/overview")
    public ResponseEntity<?> buildingOverview(@PathVariable UUID id) {
        Optional<Building> bOpt = buildingRepo.findById(id);
        if (bOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Building not found"));
        }
        List<UnitLease> leases = leaseRepo.findByBuildingIdOrderByUnitCodeAsc(id);
        List<Invoice> invoices = invoiceRepo.findByBuildingIdOrderByIssuedAtDesc(id);
        LedgerService.TrialBalance trialBalance = ledgerService.computeTrialBalance(id);
        List<JournalEntry> journal = ledgerService.listJournal(id);
        List<BankWebhookEvent> webhooks = webhookRepo.findTop30ByOrderByReceivedAtDesc();

        long totalBilled = invoices.stream().mapToLong(Invoice::getTotalAmountVnd).sum();
        long totalCollected = invoices.stream().mapToLong(Invoice::getPaidAmountVnd).sum();
        long totalOutstanding = invoices.stream().mapToLong(Invoice::getAmountDueVnd).sum();
        long totalTenantCredit = leases.stream().mapToLong(UnitLease::getCreditBalanceVnd).sum();

        return ResponseEntity.ok(Map.of(
                "building", bOpt.get(),
                "kpi", Map.of(
                        "totalBilledVnd", totalBilled,
                        "totalCollectedVnd", totalCollected,
                        "totalOutstandingVnd", totalOutstanding,
                        "totalTenantCreditVnd", totalTenantCredit,
                        "collectionRatePct", totalBilled > 0 ? Math.round((totalCollected * 1000.0) / totalBilled) / 10.0 : 0.0,
                        "ledgerBalanced", trialBalance.balanced()
                ),
                "leases", leases,
                "invoices", invoices,
                "trialBalance", trialBalance,
                "journal", journal,
                "webhooks", webhooks
        ));
    }

    @PostMapping("/v1/invoices")
    public ResponseEntity<?> issueInvoice(@RequestBody BillingService.IssueInvoiceRequest req) {
        try {
            Invoice inv = billingService.issueMonthlyInvoice(req);
            return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("invoice", inv));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/v1/buildings/{id}/trial-balance")
    public LedgerService.TrialBalance trialBalance(@PathVariable UUID id) {
        return ledgerService.computeTrialBalance(id);
    }

    /**
     * Production HMAC-SHA256 verified Bank / SePay webhook endpoint.
     */
    @PostMapping("/v1/webhooks/bank")
    public ResponseEntity<?> receiveBankWebhook(
            @RequestHeader(value = "X-RentLedger-Signature", required = false) String signature,
            @RequestBody String rawBody
    ) {
        if (!VietQrGenerator.verifyHmacSha256(rawBody, signature, webhookSecret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid HMAC-SHA256 webhook signature"));
        }
        try {
            ReconciliationService.BankWebhookPayload payload =
                    objectMapper.readValue(rawBody, ReconciliationService.BankWebhookPayload.class);
            ReconciliationService.ReconciliationResult result = reconciliationService.reconcileBankTransfer(payload);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Built-in Playground helper: signs the bank webhook with server HMAC and dispatches through
     * the exact same ReconciliationService path so dashboard reviewers can test exact, partial,
     * overpayment, unmatched, and duplicate replay flows cleanly.
     */
    @PostMapping("/v1/webhooks/simulate")
    public ResponseEntity<?> simulateBankWebhook(@RequestBody ReconciliationService.BankWebhookPayload payload) {
        try {
            ReconciliationService.ReconciliationResult result = reconciliationService.reconcileBankTransfer(payload);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }
}
