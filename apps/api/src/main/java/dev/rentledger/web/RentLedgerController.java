package dev.rentledger.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import dev.rentledger.config.RentLedgerProperties;
import dev.rentledger.domain.CsvExportEngine;
import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.entity.*;
import dev.rentledger.repo.*;
import dev.rentledger.security.AuthInterceptor;
import dev.rentledger.security.AuthPrincipal;
import dev.rentledger.security.OrganizationGuard;
import dev.rentledger.security.RequireRole;
import dev.rentledger.service.BillingService;
import dev.rentledger.service.BuildingService;
import dev.rentledger.service.LeaseService;
import dev.rentledger.service.LedgerService;
import dev.rentledger.service.ReconciliationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.*;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.stream.Collectors;

@RestController
public class RentLedgerController {

    public record VoidInvoiceRequest(@Size(max = 500) String reason) {}
    public record LateFeeRequest(@Positive @Max(1_000_000_000L) Long customFeeVnd) {}
    public record ManualMatchRequest(@NotNull UUID invoiceId) {}
    public record ReasonRequest(@NotBlank @Size(max = 500) String reason) {}
    public record RepayCreditRequest(@NotNull @Positive @Max(100_000_000_000L) Long amountVnd, @Size(max = 500) String note) {}
    public record SettleDepositRequest(@PositiveOrZero @Max(100_000_000_000L) long damageFeeVnd, @Size(max = 500) String note) {}

    private final BuildingRepository buildingRepo;
    private final UnitLeaseRepository leaseRepo;
    private final InvoiceRepository invoiceRepo;
    private final BankWebhookEventRepository webhookRepo;
    private final BillingService billingService;
    private final LeaseService leaseService;
    private final LedgerService ledgerService;
    private final ReconciliationService reconciliationService;
    private final ObjectMapper objectMapper;
    private final BuildingService buildingService;
    private final Validator validator;
    private final RentLedgerProperties props;
    private final ApplicationAvailability availability;
    private final OrganizationGuard guard;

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
            BuildingService buildingService,
            Validator validator,
            RentLedgerProperties props,
            ApplicationAvailability availability,
            OrganizationGuard guard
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
        this.buildingService = buildingService;
        this.validator = validator;
        this.props = props;
        this.availability = availability;
        this.guard = guard;
    }

    private AuthPrincipal principal(HttpServletRequest req) {
        return (AuthPrincipal) req.getAttribute(AuthInterceptor.ATTR_PRINCIPAL);
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        buildingRepo.count(); // fails without the database
        // The first accounts are created after the port is open. Until then nobody can sign in
        boolean ready = availability.getReadinessState() == ReadinessState.ACCEPTING_TRAFFIC;
        return ResponseEntity.status(ready ? 200 : 503).body(Map.of("status", ready ? "ok" : "starting", "version", "2.6.0", "service", "rentledger-api", "demo", props.isDemo()));
    }

    @GetMapping("/v1/buildings")
    @RequireRole("TENANT")
    public Map<String, Object> listBuildings(HttpServletRequest request) {
        AuthPrincipal user = principal(request);
        return Map.of("buildings", user.isTenant()
                ? leaseOf(user).flatMap(l -> buildingRepo.findById(l.getBuildingId())).stream().toList()
                : buildingRepo.findByOrganizationIdOrderByCreatedAtAsc(user.organizationId()));
    }

    @PostMapping("/v1/buildings")
    @RequireRole("LANDLORD")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createBuilding(@Valid @RequestBody BuildingService.BuildingRequest req, HttpServletRequest request) {
        return Map.of("building", buildingService.create(req, principal(request)));
    }

    @PutMapping("/v1/buildings/{id}")
    @RequireRole("LANDLORD")
    public Map<String, Object> updateBuilding(@PathVariable UUID id, @Valid @RequestBody BuildingService.BuildingRequest req, HttpServletRequest request) {
        return Map.of("building", buildingService.update(id, req, principal(request)));
    }

    private Optional<UnitLease> leaseOf(AuthPrincipal tenant) {
        return Optional.ofNullable(tenant.leaseId()).flatMap(leaseRepo::findById);
    }

    /**
     * Role-aware Building Overview:
     * - ACCOUNTANT / LANDLORD: full building KPIs, leases, invoices, trial balance, journal, unmatched queue
     * - TENANT: their own lease and its invoices, nothing about other or earlier tenants of the unit
     */
    @GetMapping("/v1/buildings/{id}/overview")
    @RequireRole("TENANT")
    public ResponseEntity<?> buildingOverview(@PathVariable UUID id, HttpServletRequest request) {
        AuthPrincipal user = principal(request);
        Optional<UnitLease> ownLease = user.isTenant() ? leaseOf(user).filter(l -> l.getBuildingId().equals(id)) : Optional.empty();
        Optional<Building> building = buildingRepo.findById(id).filter(b -> user.isTenant() ? ownLease.isPresent() : b.getOrganizationId().equals(user.organizationId()));
        if (building.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Building not found"));
        }

        if (user.isTenant()) {
            List<UnitLease> leases = List.of(ownLease.get());
            List<Invoice> invoices = invoiceRepo.findByLeaseIdOrderByIssuedAtDesc(ownLease.get().getId());
            return ResponseEntity.ok(Map.of(
                    "building", building.get(),
                    "kpi", kpi(leases, invoices, true, 0),
                    "leases", leases,
                    "invoices", invoices,
                    "trialBalance", new LedgerService.TrialBalance(List.of(), 0L, 0L, true),
                    "integrity", new LedgerService.LedgerIntegrity(0L, 0L, 0L, 0L),
                    "journal", List.of(),
                    "webhooks", List.of(),
                    "unmatchedWebhooks", List.of()
            ));
        }

        List<UnitLease> leases = leaseRepo.findByBuildingIdOrderByUnitCodeAsc(id);
        List<Invoice> invoices = invoiceRepo.findByBuildingIdOrderByIssuedAtDesc(id);
        LedgerService.TrialBalance trialBalance = ledgerService.computeTrialBalance(id);
        List<BankWebhookEvent> unmatched = reconciliationService.listUnmatched(user.organizationId());
        return ResponseEntity.ok(Map.of(
                "building", building.get(),
                "kpi", kpi(leases, invoices, trialBalance.balanced(), unmatched.size()),
                "leases", leases,
                "invoices", invoices,
                "trialBalance", trialBalance,
                "integrity", ledgerService.checkIntegrity(id),
                "journal", ledgerService.listJournal(id),
                "webhooks", webhookRepo.findTop30ByOrganizationIdOrderByReceivedAtDesc(user.organizationId()),
                "unmatchedWebhooks", unmatched
        ));
    }

    private static Map<String, Object> kpi(List<UnitLease> leases, List<Invoice> invoices, boolean balanced, int unmatched) {
        long billed = invoices.stream().filter(i -> !"VOIDED".equals(i.getStatus())).mapToLong(Invoice::getTotalAmountVnd).sum();
        long collected = invoices.stream().mapToLong(Invoice::getPaidAmountVnd).sum();
        return Map.of(
                "totalBilledVnd", billed,
                "totalCollectedVnd", collected,
                "totalOutstandingVnd", invoices.stream().mapToLong(Invoice::getAmountDueVnd).sum(),
                "totalTenantCreditVnd", leases.stream().mapToLong(UnitLease::getCreditBalanceVnd).sum(),
                "totalSecurityDepositVnd", leases.stream().mapToLong(UnitLease::getSecurityDepositVnd).sum(),
                "collectionRatePct", billed > 0 ? Math.round((collected * 1000.0) / billed) / 10.0 : 0.0,
                "ledgerBalanced", balanced,
                "unmatchedCount", unmatched
        );
    }

    @GetMapping("/v1/invoices/{id}")
    @RequireRole("TENANT")
    public ResponseEntity<?> getInvoice(@PathVariable UUID id, HttpServletRequest request) {
        AuthPrincipal user = principal(request);
        guard.invoice(user, id);
        Invoice inv = invoiceRepo.findById(id).orElseThrow();
        if (user.isTenant() && !inv.getLeaseId().equals(user.leaseId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Tenants can only access the invoices of their own lease"));
        }
        return ResponseEntity.ok(Map.of("invoice", inv));
    }

    @PostMapping("/v1/invoices")
    @RequireRole("ACCOUNTANT")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> issueInvoice(@Valid @RequestBody BillingService.IssueInvoiceRequest req, HttpServletRequest request) {
        return Map.of("invoice", billingService.issueMonthlyInvoice(req, principal(request)));
    }

    @PostMapping("/v1/buildings/{id}/batch-bill")
    @RequireRole("LANDLORD")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> batchBill(@PathVariable UUID id, @Valid @RequestBody BillingService.BatchBillRequest req, HttpServletRequest request) {
        List<Invoice> invoices = billingService.batchIssueInvoices(id, req, principal(request));
        return Map.of("invoices", invoices, "count", invoices.size());
    }

    @PostMapping("/v1/invoices/{id}/apply-credit")
    @RequireRole("ACCOUNTANT")
    public Map<String, Object> applyCredit(@PathVariable UUID id, HttpServletRequest request) {
        return Map.of("invoice", billingService.applyTenantCredit(id, principal(request)));
    }

    @PostMapping("/v1/invoices/{id}/apply-late-fee")
    @RequireRole("ACCOUNTANT")
    public Map<String, Object> applyLateFee(@PathVariable UUID id, @Valid @RequestBody(required = false) LateFeeRequest req, HttpServletRequest request) {
        return Map.of("invoice", billingService.applyLateFee(id, req != null ? req.customFeeVnd() : null, principal(request)));
    }

    @PostMapping("/v1/invoices/{id}/void")
    @RequireRole("LANDLORD")
    public Map<String, Object> voidInvoice(@PathVariable UUID id, @Valid @RequestBody(required = false) VoidInvoiceRequest req, HttpServletRequest request) {
        return Map.of("invoice", billingService.voidInvoice(id, req != null ? req.reason() : null, principal(request)));
    }

    @PostMapping("/v1/leases")
    @RequireRole("LANDLORD")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createLease(@Valid @RequestBody LeaseService.CreateLeaseRequest req, HttpServletRequest request) {
        return Map.of("lease", leaseService.createLease(req, principal(request)));
    }

    @PutMapping("/v1/leases/{id}")
    @RequireRole("LANDLORD")
    public Map<String, Object> updateLease(@PathVariable UUID id, @Valid @RequestBody LeaseService.UpdateLeaseRequest req, HttpServletRequest request) {
        return Map.of("lease", leaseService.updateLease(id, req, principal(request)));
    }

    @PostMapping("/v1/leases/{id}/settle-deposit")
    @RequireRole("LANDLORD")
    public LeaseService.DepositSettlementResult settleDeposit(@PathVariable UUID id, @Valid @RequestBody SettleDepositRequest req, HttpServletRequest request) {
        return leaseService.settleDeposit(id, req.damageFeeVnd(), req.note(), principal(request));
    }

    @PostMapping("/v1/leases/{id}/repay-credit")
    @RequireRole("LANDLORD")
    public Map<String, Object> repayCredit(@PathVariable UUID id, @Valid @RequestBody RepayCreditRequest req, HttpServletRequest request) {
        return Map.of("lease", leaseService.repayCredit(id, req.amountVnd(), req.note(), principal(request)));
    }

    @GetMapping("/v1/buildings/{id}/trial-balance")
    @RequireRole("ACCOUNTANT")
    public LedgerService.TrialBalance trialBalance(@PathVariable UUID id, HttpServletRequest request) {
        guard.building(principal(request), id);
        return ledgerService.computeTrialBalance(id);
    }

    @GetMapping("/v1/buildings/{id}/ledger-integrity")
    @RequireRole("ACCOUNTANT")
    public LedgerService.LedgerIntegrity ledgerIntegrity(@PathVariable UUID id, HttpServletRequest request) {
        guard.building(principal(request), id);
        return ledgerService.checkIntegrity(id);
    }

    @GetMapping("/v1/buildings/{id}/ledger.csv")
    @RequireRole("ACCOUNTANT")
    public ResponseEntity<String> exportLedgerCsv(@PathVariable UUID id, HttpServletRequest request) {
        guard.building(principal(request), id);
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
    public Map<String, Object> listUnmatchedWebhooks(HttpServletRequest request) {
        return Map.of("events", reconciliationService.listUnmatched(principal(request).organizationId()));
    }

    @PostMapping("/v1/webhooks/{id}/manual-match")
    @RequireRole("ACCOUNTANT")
    public ReconciliationService.ReconciliationResult manualMatch(@PathVariable UUID id, @Valid @RequestBody ManualMatchRequest req, HttpServletRequest request) {
        return reconciliationService.manualMatchUnmatchedWebhook(id, req.invoiceId(), principal(request));
    }

    @PostMapping("/v1/webhooks/{id}/return")
    @RequireRole("LANDLORD")
    public Map<String, Object> returnTransfer(@PathVariable UUID id, @Valid @RequestBody ReasonRequest req, HttpServletRequest request) {
        return Map.of("event", reconciliationService.returnUnmatchedTransfer(id, req.reason(), principal(request)));
    }

    @PostMapping("/v1/webhooks/{id}/undo-match")
    @RequireRole("LANDLORD")
    public Map<String, Object> undoMatch(@PathVariable UUID id, @Valid @RequestBody ReasonRequest req, HttpServletRequest request) {
        return Map.of("event", reconciliationService.undoMatch(id, req.reason(), principal(request)));
    }

    @GetMapping("/v1/invoices/{id}/transfers")
    @RequireRole("ACCOUNTANT")
    public Map<String, Object> transfersOfInvoice(@PathVariable UUID id, HttpServletRequest request) {
        guard.invoice(principal(request), id);
        return Map.of("events", reconciliationService.transfersOf(id));
    }

    /**
     * Bank transfers, public but signed with HMAC-SHA256 over the raw body. 4xx: sending it again does not help.
     * Everything that is not the fault of the sender stays a 5xx, so that the transfer comes again.
     */
    @PostMapping("/v1/webhooks/bank")
    public ResponseEntity<?> receiveBankWebhook(
            @RequestHeader(value = "X-RentLedger-Signature", required = false) String signature,
            @RequestBody String rawBody
    ) {
        if (!VietQrGenerator.verifyHmacSha256(rawBody, signature, props.webhookSecret())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid HMAC-SHA256 webhook signature"));
        }
        ReconciliationService.BankWebhookPayload payload;
        try {
            payload = objectMapper.readValue(rawBody, ReconciliationService.BankWebhookPayload.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("The body is not a bank transfer in JSON");
        }
        if (payload == null) throw new IllegalArgumentException("The body is empty");
        String problems = validator.validate(payload).stream()
                .map(v -> v.getPropertyPath() + " " + v.getMessage())
                .sorted()
                .collect(Collectors.joining("; "));
        if (!problems.isEmpty()) throw new IllegalArgumentException(problems);
        return ResponseEntity.ok(reconciliationService.reconcileBankTransfer(payload));
    }
}
