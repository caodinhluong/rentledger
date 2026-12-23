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

import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RentLedgerStressIT {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper mapper;

    @Value("${rentledger.webhook-secret:rentledger-dev-webhook-secret}")
    private String webhookSecret;

    private String loginLandlord() throws Exception {
        ResponseEntity<String> res = rest.postForEntity(
                "/v1/auth/login",
                Map.of("email", "landlord@rentledger.dev", "password", "rentledger123"),
                String.class
        );
        return mapper.readTree(res.getBody()).get("accessToken").asText();
    }

    private HttpHeaders authHeaders(String token) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.setBearerAuth(token);
        return h;
    }

    @Test
    void twentyConcurrentDuplicateWebhookReplaysProcessExactlyOnceWithoutErrors() throws Exception {
        String token = loginLandlord();
        String buildingId = mapper.readTree(
                rest.exchange("/v1/buildings", HttpMethod.GET, new HttpEntity<>(authHeaders(token)), String.class).getBody()
        ).get("buildings").get(0).get("id").asText();

        // Create dedicated lease & invoice
        String leaseId = mapper.readTree(rest.exchange(
                "/v1/leases", HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "buildingId", buildingId,
                        "unitCode", "S101",
                        "tenantName", "Stress Replay Tenant",
                        "occupants", 1,
                        "monthlyRentVnd", 4_000_000L,
                        "securityDepositVnd", 0L,
                        "initialElecMeter", 0,
                        "initialWaterMeter", 0
                ), authHeaders(token)), String.class
        ).getBody()).get("lease").get("id").asText();

        JsonNode inv = mapper.readTree(rest.exchange(
                "/v1/invoices", HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "leaseId", leaseId,
                        "billingPeriod", "2028-01",
                        "daysOccupied", 30,
                        "daysInMonth", 30,
                        "newElecMeter", 0,
                        "newWaterMeter", 0
                ), authHeaders(token)), String.class
        ).getBody()).get("invoice");
        String refCode = inv.get("referenceCode").asText();
        String invId = inv.get("id").asText();

        String sharedTxId = "FT_STRESS_DUP_" + UUID.randomUUID().toString().substring(0, 8);
        String rawBody = mapper.writeValueAsString(Map.of(
                "externalTxId", sharedTxId,
                "bankCode", "MB",
                "amountVnd", 1_000_000L,
                "memo", "STRESS REPLAY " + refCode
        ));
        String sig = VietQrGenerator.computeHmacSha256(rawBody, webhookSecret);

        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        for (int i = 0; i < 20; i++) {
            futures.add(pool.submit(() -> {
                gate.await();
                HttpHeaders h = new HttpHeaders();
                h.setContentType(MediaType.APPLICATION_JSON);
                h.set("X-RentLedger-Signature", sig);
                return rest.postForEntity("/v1/webhooks/bank", new HttpEntity<>(rawBody, h), String.class);
            }));
        }
        gate.countDown();

        int processedCount = 0;
        int deduplicatedCount = 0;
        for (Future<ResponseEntity<String>> f : futures) {
            ResponseEntity<String> r = f.get(30, TimeUnit.SECONDS);
            assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
            boolean dedup = mapper.readTree(r.getBody()).get("deduplicated").asBoolean();
            if (dedup) deduplicatedCount++;
            else processedCount++;
        }
        pool.shutdown();

        assertThat(processedCount).isEqualTo(1);
        assertThat(deduplicatedCount).isEqualTo(19);

        // Invoice must be credited ONCE (1,000,000 VND), never 20x!
        JsonNode updatedInv = mapper.readTree(
                rest.exchange("/v1/invoices/" + invId, HttpMethod.GET, new HttpEntity<>(authHeaders(token)), String.class).getBody()
        ).get("invoice");
        assertThat(updatedInv.get("paidAmountVnd").asLong()).isEqualTo(1_000_000L);
    }

    @Test
    void twelveConcurrentPartialPaymentsSplitExactlyBetweenInvoiceAndAccount2100Credit() throws Exception {
        String token = loginLandlord();
        String buildingId = mapper.readTree(
                rest.exchange("/v1/buildings", HttpMethod.GET, new HttpEntity<>(authHeaders(token)), String.class).getBody()
        ).get("buildings").get(0).get("id").asText();

        // Create lease with 4,350,000 rent + 150,000 service (1 occupant, 0 elec/water) = EXACTLY 4,500,000 VND invoice!
        String leaseId = mapper.readTree(rest.exchange(
                "/v1/leases", HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "buildingId", buildingId,
                        "unitCode", "S202",
                        "tenantName", "Stress Partial Tenant",
                        "occupants", 1,
                        "monthlyRentVnd", 4_350_000L,
                        "securityDepositVnd", 0L,
                        "initialElecMeter", 0,
                        "initialWaterMeter", 0
                ), authHeaders(token)), String.class
        ).getBody()).get("lease").get("id").asText();

        JsonNode inv = mapper.readTree(rest.exchange(
                "/v1/invoices", HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "leaseId", leaseId,
                        "billingPeriod", "2028-02",
                        "daysOccupied", 30,
                        "daysInMonth", 30,
                        "newElecMeter", 0,
                        "newWaterMeter", 0
                ), authHeaders(token)), String.class
        ).getBody()).get("invoice");
        String refCode = inv.get("referenceCode").asText();
        String invId = inv.get("id").asText();
        assertThat(inv.get("totalAmountVnd").asLong()).isEqualTo(4_500_000L);

        // Fire 12 distinct 500,000 VND transfers simultaneously (= 6,000,000 VND total)!
        // Must apply EXACTLY 4,500,000 VND to invoice (PAID) and EXACTLY 1,500,000 VND to Account 2100 credit!
        ExecutorService pool = Executors.newFixedThreadPool(12);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        for (int i = 0; i < 12; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                gate.await();
                String body = mapper.writeValueAsString(Map.of(
                        "externalTxId", "FT_STRESS_PART_" + idx + "_" + UUID.randomUUID().toString().substring(0, 6),
                        "bankCode", "VCB",
                        "amountVnd", 500_000L,
                        "memo", "PARTIAL BURST #" + idx + " " + refCode
                ));
                HttpHeaders h = new HttpHeaders();
                h.setContentType(MediaType.APPLICATION_JSON);
                h.set("X-RentLedger-Signature", VietQrGenerator.computeHmacSha256(body, webhookSecret));
                return rest.postForEntity("/v1/webhooks/bank", new HttpEntity<>(body, h), String.class);
            }));
        }
        gate.countDown();

        long sumApplied = 0L;
        long sumOverpaid = 0L;
        for (Future<ResponseEntity<String>> f : futures) {
            ResponseEntity<String> r = f.get(30, TimeUnit.SECONDS);
            assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode res = mapper.readTree(r.getBody());
            assertThat(res.get("deduplicated").asBoolean()).isFalse();
            sumApplied += res.get("appliedToInvoiceVnd").asLong();
            sumOverpaid += res.get("overpaymentCreditedVnd").asLong();
        }
        pool.shutdown();

        assertThat(sumApplied).isEqualTo(4_500_000L);
        assertThat(sumOverpaid).isEqualTo(1_500_000L);

        JsonNode updatedInv = mapper.readTree(
                rest.exchange("/v1/invoices/" + invId, HttpMethod.GET, new HttpEntity<>(authHeaders(token)), String.class).getBody()
        ).get("invoice");
        assertThat(updatedInv.get("status").asText()).isEqualTo("PAID");
        assertThat(updatedInv.get("paidAmountVnd").asLong()).isEqualTo(4_500_000L);

        // Verify Trial Balance remains strictly BALANCED (DR == CR) after high concurrency!
        JsonNode tb = mapper.readTree(
                rest.exchange("/v1/buildings/" + buildingId + "/trial-balance", HttpMethod.GET, new HttpEntity<>(authHeaders(token)), String.class).getBody()
        );
        assertThat(tb.get("balanced").asBoolean()).isTrue();
        assertThat(tb.get("totalDebits").asLong()).isEqualTo(tb.get("totalCredits").asLong());
    }
}
