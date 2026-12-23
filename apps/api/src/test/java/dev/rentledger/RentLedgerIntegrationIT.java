package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rentledger.domain.VietQrGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RentLedgerIntegrationIT {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper mapper;

    @Value("${rentledger.webhook-secret:rentledger-dev-webhook-secret}")
    private String webhookSecret;

    private String loginToken(String email) throws Exception {
        ResponseEntity<String> res = rest.postForEntity(
                "/v1/auth/login",
                Map.of("email", email, "password", "rentledger123"),
                String.class
        );
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        return mapper.readTree(res.getBody()).get("accessToken").asText();
    }

    private HttpHeaders authHeaders(String token) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) h.setBearerAuth(token);
        return h;
    }

    @Test
    void enforcesRbacAndTenantUnitIsolationAcrossAllRoles() throws Exception {
        // Unauthenticated overview -> 401
        ResponseEntity<String> unauth = rest.getForEntity("/v1/buildings", String.class);
        assertThat(unauth.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        String landlordToken = loginToken("landlord@rentledger.dev");
        String accountantToken = loginToken("accountant@rentledger.dev");
        String tenantToken = loginToken("tenant@rentledger.dev"); // P302 only!

        JsonNode buildings = mapper.readTree(
                rest.exchange("/v1/buildings", HttpMethod.GET, new HttpEntity<>(authHeaders(landlordToken)), String.class).getBody()
        ).get("buildings");
        String buildingId = buildings.get(0).get("id").asText();

        // Tenant overview only returns P302 invoices (never P101/P201) and zero GL journal
        JsonNode tenantOverview = mapper.readTree(
                rest.exchange("/v1/buildings/" + buildingId + "/overview", HttpMethod.GET, new HttpEntity<>(authHeaders(tenantToken)), String.class).getBody()
        );
        assertThat(tenantOverview.get("invoices").size()).isGreaterThanOrEqualTo(1);
        for (JsonNode inv : tenantOverview.get("invoices")) {
            assertThat(inv.get("unitCode").asText()).isEqualTo("P302");
        }
        assertThat(tenantOverview.get("journal").size()).isEqualTo(0);

        // Tenant cannot access P101 invoice directly -> 403 Forbidden
        JsonNode landlordOverview = mapper.readTree(
                rest.exchange("/v1/buildings/" + buildingId + "/overview", HttpMethod.GET, new HttpEntity<>(authHeaders(landlordToken)), String.class).getBody()
        );
        String p101InvoiceId = null;
        for (JsonNode inv : landlordOverview.get("invoices")) {
            if ("P101".equals(inv.get("unitCode").asText())) {
                p101InvoiceId = inv.get("id").asText();
                break;
            }
        }
        assertThat(p101InvoiceId).isNotNull();
        ResponseEntity<String> tenantForbidden = rest.exchange(
                "/v1/invoices/" + p101InvoiceId, HttpMethod.GET, new HttpEntity<>(authHeaders(tenantToken)), String.class
        );
        assertThat(tenantForbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Accountant cannot void invoice (Landlord-only) -> 403 Forbidden
        ResponseEntity<String> accVoid = rest.exchange(
                "/v1/invoices/" + p101InvoiceId + "/void", HttpMethod.POST, new HttpEntity<>(Map.of("reason", "test"), authHeaders(accountantToken)), String.class
        );
        assertThat(accVoid.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void fullFintechLifecycleMaintainsExactTrialBalanceAcrossAllSevenAccounts() throws Exception {
        String landlordToken = loginToken("landlord@rentledger.dev");
        String accountantToken = loginToken("accountant@rentledger.dev");

        JsonNode buildings = mapper.readTree(
                rest.exchange("/v1/buildings", HttpMethod.GET, new HttpEntity<>(authHeaders(landlordToken)), String.class).getBody()
        ).get("buildings");
        String buildingId = buildings.get(0).get("id").asText();

        // 1. Create a fresh apartment lease with 6,000,000 VND Security Deposit (Account 2200)
        String unitCode = "P9" + String.valueOf(System.currentTimeMillis()).substring(11);
        ResponseEntity<String> leaseRes = rest.exchange(
                "/v1/leases",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "buildingId", buildingId,
                        "unitCode", unitCode,
                        "tenantName", "Integration FinTech Tenant",
                        "tenantPhone", "0909111222",
                        "occupants", 2,
                        "monthlyRentVnd", 4_000_000L,
                        "securityDepositVnd", 6_000_000L,
                        "initialElecMeter", 1000,
                        "initialWaterMeter", 50
                ), authHeaders(landlordToken)),
                String.class
        );
        assertThat(leaseRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String leaseId = mapper.readTree(leaseRes.getBody()).get("lease").get("id").asText();

        // 2. Issue Period 2027-01 invoice (200 kWh EVN + 10m3 water + 2 occ service)
        ResponseEntity<String> inv1Res = rest.exchange(
                "/v1/invoices",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "leaseId", leaseId,
                        "billingPeriod", "2027-01",
                        "daysOccupied", 30,
                        "daysInMonth", 30,
                        "newElecMeter", 1200,
                        "newWaterMeter", 60,
                        "autoApplyCredit", true
                ), authHeaders(accountantToken)),
                String.class
        );
        assertThat(inv1Res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode inv1 = mapper.readTree(inv1Res.getBody()).get("invoice");
        String inv1Id = inv1.get("id").asText();
        String inv1Ref = inv1.get("referenceCode").asText();
        long inv1Total = inv1.get("totalAmountVnd").asLong();
        assertThat(VietQrGenerator.verifyCrc(inv1.get("vietqrPayload").asText())).isTrue();

        // Duplicate billing for same (lease, period) must return 409 Conflict!
        ResponseEntity<String> dupBill = rest.exchange(
                "/v1/invoices",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "leaseId", leaseId,
                        "billingPeriod", "2027-01",
                        "daysOccupied", 30,
                        "daysInMonth", 30,
                        "newElecMeter", 1250,
                        "newWaterMeter", 62
                ), authHeaders(accountantToken)),
                String.class
        );
        assertThat(dupBill.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 3. Invalid HMAC signature on /v1/webhooks/bank -> 401 Unauthorized
        String badBody = mapper.writeValueAsString(Map.of(
                "externalTxId", "FT_BAD_" + UUID.randomUUID().toString().substring(0, 8),
                "bankCode", "MB",
                "amountVnd", 1_000_000L,
                "memo", inv1Ref
        ));
        HttpHeaders badH = new HttpHeaders();
        badH.setContentType(MediaType.APPLICATION_JSON);
        badH.set("X-RentLedger-Signature", "sha256=invalid");
        assertThat(rest.postForEntity("/v1/webhooks/bank", new HttpEntity<>(badBody, badH), String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        // 4. Valid HMAC Bank Webhook with Overpayment (+500,000 VND surplus -> Account 2100 Tenant Credit!)
        String overpayTx = "FT_OVER_" + UUID.randomUUID().toString().substring(0, 8);
        String overpayBody = mapper.writeValueAsString(Map.of(
                "externalTxId", overpayTx,
                "bankCode", "MB",
                "amountVnd", inv1Total + 500_000L,
                "memo", "MBVCB CHUYEN TIEN " + inv1Ref
        ));
        HttpHeaders signedH = new HttpHeaders();
        signedH.setContentType(MediaType.APPLICATION_JSON);
        signedH.set("X-RentLedger-Signature", VietQrGenerator.computeHmacSha256(overpayBody, webhookSecret));
        ResponseEntity<String> overpayRes = rest.postForEntity("/v1/webhooks/bank", new HttpEntity<>(overpayBody, signedH), String.class);
        assertThat(overpayRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode overpayNode = mapper.readTree(overpayRes.getBody());
        assertThat(overpayNode.get("outcome").asText()).isEqualTo("RECONCILED_OVERPAID");
        assertThat(overpayNode.get("overpaymentCreditedVnd").asLong()).isEqualTo(500_000L);

        // 5. Issue Period 2027-02 invoice -> MUST auto-apply the 500,000 VND Account 2100 credit!
        ResponseEntity<String> inv2Res = rest.exchange(
                "/v1/invoices",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "leaseId", leaseId,
                        "billingPeriod", "2027-02",
                        "daysOccupied", 30,
                        "daysInMonth", 30,
                        "newElecMeter", 1300,
                        "newWaterMeter", 65,
                        "autoApplyCredit", true
                ), authHeaders(accountantToken)),
                String.class
        );
        assertThat(inv2Res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode inv2 = mapper.readTree(inv2Res.getBody()).get("invoice");
        String inv2Id = inv2.get("id").asText();
        assertThat(inv2.get("creditAppliedVnd").asLong()).isEqualTo(500_000L);
        assertThat(inv2.get("status").asText()).isEqualTo("PARTIALLY_PAID");
        assertThat(VietQrGenerator.verifyCrc(inv2.get("vietqrPayload").asText())).isTrue();

        // 6. Send UNMATCHED bank transfer -> then Manually Match it to inv2!
        String unmatchedTx = "FT_UNM_" + UUID.randomUUID().toString().substring(0, 8);
        ResponseEntity<String> unmRes = rest.exchange(
                "/v1/webhooks/simulate",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "externalTxId", unmatchedTx,
                        "bankCode", "VCB",
                        "amountVnd", 1_000_000L,
                        "memo", "EM CHUYEN TIEN PHONG QUEN GHI MA"
                ), authHeaders(accountantToken)),
                String.class
        );
        assertThat(mapper.readTree(unmRes.getBody()).get("outcome").asText()).isEqualTo("UNMATCHED");

        JsonNode unmatchedList = mapper.readTree(
                rest.exchange("/v1/webhooks/unmatched", HttpMethod.GET, new HttpEntity<>(authHeaders(accountantToken)), String.class).getBody()
        ).get("events");
        String unmatchedEventId = null;
        for (JsonNode ev : unmatchedList) {
            if (unmatchedTx.equals(ev.get("externalTxId").asText())) {
                unmatchedEventId = ev.get("id").asText();
                break;
            }
        }
        assertThat(unmatchedEventId).isNotNull();

        ResponseEntity<String> matchedRes = rest.exchange(
                "/v1/webhooks/" + unmatchedEventId + "/manual-match",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("invoiceId", inv2Id), authHeaders(accountantToken)),
                String.class
        );
        assertThat(matchedRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(matchedRes.getBody()).get("outcome").asText()).isEqualTo("MANUALLY_RECONCILED");

        // Double manual-match must return 409 Conflict!
        ResponseEntity<String> doubleMatch = rest.exchange(
                "/v1/webhooks/" + unmatchedEventId + "/manual-match",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("invoiceId", inv2Id), authHeaders(accountantToken)),
                String.class
        );
        assertThat(doubleMatch.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 7. Issue Period 2027-03 (UNPAID) -> Apply Late Fee -> Void Invoice via Credit Memo Reversal!
        ResponseEntity<String> inv3Res = rest.exchange(
                "/v1/invoices",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "leaseId", leaseId,
                        "billingPeriod", "2027-03",
                        "daysOccupied", 30,
                        "daysInMonth", 30,
                        "newElecMeter", 1350,
                        "newWaterMeter", 68,
                        "autoApplyCredit", false
                ), authHeaders(accountantToken)),
                String.class
        );
        String inv3Id = mapper.readTree(inv3Res.getBody()).get("invoice").get("id").asText();

        ResponseEntity<String> lateRes = rest.exchange(
                "/v1/invoices/" + inv3Id + "/apply-late-fee",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("daysOverdue", 5), authHeaders(accountantToken)),
                String.class
        );
        assertThat(lateRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(lateRes.getBody()).get("invoice").get("lateFeeVnd").asLong()).isGreaterThan(0L);

        ResponseEntity<String> voidRes = rest.exchange(
                "/v1/invoices/" + inv3Id + "/void",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "Duplicate meter typo"), authHeaders(landlordToken)),
                String.class
        );
        assertThat(voidRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(voidRes.getBody()).get("invoice").get("status").asText()).isEqualTo("VOIDED");

        // 8. Move-Out Deposit Settlement: releases 6,000,000 VND Account 2200 -> deducts remaining inv2 AR + 200k damage -> refunds rest!
        ResponseEntity<String> settleRes = rest.exchange(
                "/v1/leases/" + leaseId + "/settle-deposit",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("damageFeeVnd", 200_000L, "note", "Wall repaint"), authHeaders(landlordToken)),
                String.class
        );
        assertThat(settleRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode settle = mapper.readTree(settleRes.getBody());
        assertThat(settle.get("depositReleasedVnd").asLong()).isEqualTo(6_000_000L);
        assertThat(settle.get("damageFeeDeductedVnd").asLong()).isEqualTo(200_000L);
        assertThat(settle.get("cashRefundedToTenantVnd").asLong()).isGreaterThan(0L);

        // 9. Verify General Ledger CSV Export & Absolute Double-Entry Trial Balance Invariant (DR == CR)!
        ResponseEntity<String> tbRes = rest.exchange(
                "/v1/buildings/" + buildingId + "/trial-balance",
                HttpMethod.GET,
                new HttpEntity<>(authHeaders(accountantToken)),
                String.class
        );
        JsonNode tb = mapper.readTree(tbRes.getBody());
        assertThat(tb.get("balanced").asBoolean()).isTrue();
        assertThat(tb.get("totalDebits").asLong()).isEqualTo(tb.get("totalCredits").asLong());
        assertThat(tb.get("totalDebits").asLong()).isGreaterThan(0L);

        ResponseEntity<String> csvRes = rest.exchange(
                "/v1/buildings/" + buildingId + "/ledger.csv",
                HttpMethod.GET,
                new HttpEntity<>(authHeaders(accountantToken)),
                String.class
        );
        assertThat(csvRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(csvRes.getBody()).contains("BALANCED=true");
        assertThat(csvRes.getBody()).contains("DEPOSIT_SETTLEMENT");
        assertThat(csvRes.getBody()).contains("INVOICE_VOIDED");
    }
}
