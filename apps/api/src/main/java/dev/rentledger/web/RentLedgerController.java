package dev.rentledger.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rentledger.domain.CsvExportEngine;
import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.entity.*;
import dev.rentledger.repo.*;
import dev.rentledger.security.AuthInterceptor;
import dev.rentledger.security.AuthPrincipal;
import dev.rentledger.security.RequireRole;
import dev.rentledger.service.BillingService;
import dev.rentledger.service.LeaseService;
import dev.rentledger.service.LedgerService;
import dev.rentledger.service.ReconciliationService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

@RestController
public class RentLedgerController {

    public record VoidInvoiceRequest(String reason) {}
    public record LateFeeRequest(int daysOverdue, Long customFeeVnd) {}
    public record ManualMatchRequest(UUID invoiceId) {}
    public record SettleDepositRequest(long damageFeeVnd, String note) {}

    private final BuildingRepository buildingRepo;
    private final UnitLeaseRepository leaseRepo;
    private final InvoiceRepository invoiceRepo;
    private final BankWebhookEventRepository webhookRepo;
    private final BillingService billingService;
    private final LeaseService leaseService;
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
            LeaseService leaseService,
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
        this.leaseService = leaseService;
        this.ledgerService = ledgerService;
        this.reconciliationService = reconciliationService;
        this.objectMapper = objectMapper;
        this.webhookSecret = webhookSecret;
    }

    private AuthPrincipal principal(HttpServletRequest req) {
        return (AuthPrincipal) req.getAttribute(AuthInterceptor.ATTR_PRINCIPAL);
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of(
                "status", "ok",
                "version", "2.0.0",
                "service", "rentledger-api",
                "javaVersion", System.getProperty("java.version"),
                "buildings", buildingRepo.count(),
                "invoices", invoiceRepo.count(),
                "timestamp", Instant.now().toString()
        );
    }

    @GetMapping("/v1/buildings")
    @RequireRole("TENANT")
    public Map<String, Object> listBuildings() {
        return Map.of("buildings", buildingRepo.findAll());
    }

    /**
     * Role-aware Building Overview:
     * - ACCOUNTANT / LANDLORD: full building KPIs, leases, invoices, trial balance, journal, unmatched queue
     * - TENANT: strictly isolated to their assigned unitCode (zero visibility into other units or full GL)
     */
    @GetMapping("/v1/buildings/{id}/overview")
    @RequireRole("TENANT")
    public ResponseEntity<?> buildingOverview(@PathVariable UUID id, HttpServletRequest request) {
        Optional<Building> bOpt = buildingRepo.findById(id);
        if (bOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Building not found"));
        }

        AuthPrincipal user = principal(request);
        if (user.isTenant()) {
            String unit = user.unitCode() != null ? user.unitCode() : "";
            List<UnitLease> leases = leaseRepo.findByBuildingIdAndUnitCodeOrderByUnitCodeAsc(id, unit);
            List<Invoice> invoices = invoiceRepo.findByBuildingIdAndUnitCodeOrderByIssuedAtDesc(id, unit);
            long totalBilled = invoices.stream().filter(i -> !"VOIDED".equals(i.getStatus())).mapToLong(Invoice::getTotalAmountVnd).sum();
            long totalCollected = invoices.stream().mapToLong(Invoice::getPaidAmountVnd).sum();
            long totalOutstanding = invoices.stream().mapToLong(Invoice::getAmountDueVnd).sum();
            long totalTenantCredit = leases.stream().mapToLong(UnitLease::getCreditBalanceVnd).sum();
            long totalDeposits = leases.stream().mapToLong(UnitLease::getSecurityDepositVnd).sum();

            return ResponseEntity.ok(Map.of(
                    "building", bOpt.get(),
                    "kpi", Map.of(
                            "totalBilledVnd", totalBilled,
                            "totalCollectedVnd", totalCollected,
                            "totalOutstandingVnd", totalOutstanding,
                            "totalTenantCreditVnd", totalTenantCredit,
                            "totalSecurityDepositVnd", totalDeposits,
                            "collectionRatePct", totalBilled > 0 ? Math.round((totalCollected * 1000.0) / totalBilled) / 10.0 : 0.0,
                            "ledgerBalanced", true,
                            "unmatchedCount", 0
                    ),
                    "leases", leases,
                    "invoices", invoices,
                    "trialBalance", new LedgerService.TrialBalance(List.of(), 0L, 0L, true),
                    "journal", List.of(),
                    "webhooks", List.of(),
                    "unmatchedWebhooks", List.of()
            ));
        }

        List<UnitLease> leases = leaseRepo.findByBuildingIdOrderByUnitCodeAsc(id);
        List<Invoice> invoices = invoiceRepo.findByBuildingIdOrderByIssuedAtDesc(id);
        LedgerService.TrialBalance trialBalance = ledgerService.computeTrialBalance(id);
        List<JournalEntry> journal = ledgerService.listJournal(id);
        List<BankWebhookEvent> webhooks = webhookRepo.findTop30ByOrderByReceivedAtDesc();
        List<BankWebhookEvent> unmatched = reconciliationService.listUnmatched();

        long totalBilled = invoices.stream().filter(i -> !"VOIDED".equals(i.getStatus())).mapToLong(Invoice::getTotalAmountVnd).sum();
        long totalCollected = invoices.stream().mapToLong(Invoice::getPaidAmountVnd).sum();
        long totalOutstanding = invoices.stream().mapToLong(Invoice::getAmountDueVnd).sum();
        long totalTenantCredit = leases.stream().mapToLong(UnitLease::getCreditBalanceVnd).sum();
        long totalDeposits = leases.stream().mapToLong(UnitLease::getSecurityDepositVnd).sum();

        return ResponseEntity.ok(Map.of(
                "building", bOpt.get(),
                "kpi", Map.of(
                        "totalBilledVnd", totalBilled,
                        "totalCollectedVnd", totalCollected,
                        "totalOutstandingVnd", totalOutstanding,
                        "totalTenantCreditVnd", totalTenantCredit,
                        "totalSecurityDepositVnd", totalDeposits,
                        "collectionRatePct", totalBilled > 0 ? Math.round((totalCollected * 1000.0) / totalBilled) / 10.0 : 0.0,
                        "ledgerBalanced", trialBalance.balanced(),
                        "unmatchedCount", unmatched.size()
                ),
                "leases", leases,
                "invoices", invoices,
                "trialBalance", trialBalance,
                "journal", journal,
                "webhooks", webhooks,
                "unmatchedWebhooks", unmatched
        ));
    }

    @GetMapping("/v1/invoices/{id}")
    @RequireRole("TENANT")
    public ResponseEntity<?> getInvoice(@PathVariable UUID id, HttpServletRequest request) {
        Optional<Invoice> invOpt = invoiceRepo.findById(id);
        if (invOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Invoice not found"));
        }
        Invoice inv = invOpt.get();
        AuthPrincipal user = principal(request);
        if (user.isTenant() && (user.unitCode() == null || !user.unitCode().equalsIgnoreCase(inv.getUnitCode()))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Tenants can only access invoices for their assigned unit"));
        }
        return ResponseEntity.ok(Map.of("invoice", inv));
    }

    @PostMapping("/v1/invoices")
    @RequireRole("ACCOUNTANT")
    public ResponseEntity<?> issueInvoice(@RequestBody BillingService.IssueInvoiceRequest req, HttpServletRequest request) {
        try {
            Invoice inv = billingService.issueMonthlyInvoice(req, principal(request).email());
            return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("invoice", inv));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/v1/buildings/{id}/batch-bill")
    @RequireRole("LANDLORD")
    public ResponseEntity<?> batchBill(@PathVariable UUID id, @RequestBody BillingService.BatchBillRequest req, HttpServletRequest request) {
        try {
            List<Invoice> invoices = billingService.batchIssueInvoices(id, req, principal(request).email());
            return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("invoices", invoices, "count", invoices.size()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/v1/invoices/{id}/apply-credit")
    @RequireRole("ACCOUNTANT")
    public ResponseEntity<?> applyCredit(@PathVariable UUID id, HttpServletRequest request) {
        try {
            Invoice inv = billingService.applyTenantCredit(id, principal(request).email());
            return ResponseEntity.ok(Map.of("invoice", inv));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/v1/invoices/{id}/apply-late-fee")
    @RequireRole("ACCOUNTANT")
    public ResponseEntity<?> applyLateFee(@PathVariable UUID id, @RequestBody LateFeeRequest req, HttpServletRequest request) {
        try {
            Invoice inv = billingService.applyLateFee(id, req.daysOverdue(), req.customFeeVnd(), principal(request).email());
            return ResponseEntity.ok(Map.of("invoice", inv));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/v1/invoices/{id}/void")
    @RequireRole("LANDLORD")
    public ResponseEntity<?> voidInvoice(@PathVariable UUID id, @RequestBody(required = false) VoidInvoiceRequest req, HttpServletRequest request) {
        try {
            String reason = req != null ? req.reason() : "Voided by landlord";
            Invoice inv = billingService.voidInvoice(id, reason, principal(request).email());
            return ResponseEntity.ok(Map.of("invoice", inv));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/v1/leases")
    @RequireRole("LANDLORD")
    public ResponseEntity<?> createLease(@RequestBody LeaseService.CreateLeaseRequest req, HttpServletRequest request) {
        try {
            UnitLease lease = leaseService.createLease(req, principal(request).email());
            return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("lease", lease));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/v1/leases/{id}/settle-deposit")
    @RequireRole("LANDLORD")
    public ResponseEntity<?> settleDeposit(@PathVariable UUID id, @RequestBody SettleDepositRequest req, HttpServletRequest request) {
        try {
            LeaseService.DepositSettlementResult res = leaseService.settleDeposit(
                    id, req.damageFeeVnd(), req.note(), principal(request).email()
            );
            return ResponseEntity.ok(res);
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/v1/buildings/{id}/trial-balance")
    @RequireRole("ACCOUNTANT")
    public LedgerService.TrialBalance trialBalance(@PathVariable UUID id) {
        return ledgerService.computeTrialBalance(id);
    }

    @GetMapping("/v1/buildings/{id}/ledger.csv")
    @RequireRole("ACCOUNTANT")
    public ResponseEntity<String> exportLedgerCsv(@PathVariable UUID id) {
        List<JournalEntry> journal = ledgerService.listJournal(id);
        LedgerService.TrialBalance tb = ledgerService.computeTrialBalance(id);
        String csv = CsvExportEngine.buildLedgerCsv(journal, tb);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"rentledger-gl.csv\"")
                .contentType(MediaType.parseMediaType("text/csv; charset=utf-8"))
                .body(csv);
    }

    @GetMapping("/v1/webhooks/unmatched")
    @RequireRole("ACCOUNTANT")
    public Map<String, Object> listUnmatchedWebhooks() {
        return Map.of("events", reconciliationService.listUnmatched());
    }

    @PostMapping("/v1/webhooks/{id}/manual-match")
    @RequireRole("ACCOUNTANT")
    public ResponseEntity<?> manualMatch(@PathVariable UUID id, @RequestBody ManualMatchRequest req, HttpServletRequest request) {
        if (req.invoiceId() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "invoiceId is required"));
        }
        try {
            ReconciliationService.ReconciliationResult res = reconciliationService.manualMatchUnmatchedWebhook(
                    id, req.invoiceId(), principal(request).email()
            );
            return ResponseEntity.ok(res);
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * Production HMAC-SHA256 verified Bank / SePay webhook endpoint (public, HMAC-guarded).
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
     * Built-in Playground helper guarded by Accountant+ RBAC.
     */
    @PostMapping("/v1/webhooks/simulate")
    @RequireRole("ACCOUNTANT")
    public ResponseEntity<?> simulateBankWebhook(@RequestBody ReconciliationService.BankWebhookPayload payload) {
        try {
            ReconciliationService.ReconciliationResult result = reconciliationService.reconcileBankTransfer(payload);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }
}
