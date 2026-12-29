package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.rentledger.config.RentLedgerProperties;
import dev.rentledger.domain.VietQrGenerator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class ApiTestSupport {

    static final long RENT = 3_000_000L;

    record Reply(int status, JsonNode body) {}

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired RentLedgerProperties props;

    Reply call(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) headers.setBearerAuth(token);
        return exchange(method, path, headers, body);
    }

    private Reply exchange(HttpMethod method, String path, HttpHeaders headers, Object body) {
        try {
            ResponseEntity<String> res = rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
            String text = res.getBody();
            return new Reply(res.getStatusCode().value(), text == null || !text.startsWith("{") ? null : mapper.readTree(text));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    Reply get(String path, String token) {
        return call(HttpMethod.GET, path, token, null);
    }

    Reply post(String path, String token, Object body) {
        return call(HttpMethod.POST, path, token, body);
    }

    private static final Map<String, String> TOKENS = new ConcurrentHashMap<>();

    /** One session per demo account for all tests, because checking a password is slow on purpose. */
    String login(String who) {
        return TOKENS.computeIfAbsent(who, w -> signIn(w + "@rentledger.dev", "rentledger123").body().get("accessToken").asText());
    }

    Reply signIn(String email, String password) {
        return post("/v1/auth/login", null, Map.of("email", email, "password", password));
    }

    String invite(String landlord, String role, String leaseId) {
        Map<String, Object> body = new HashMap<>();
        body.put("role", role);
        body.put("leaseId", leaseId);
        return post("/v1/invitations", landlord, body).body().get("code").asText();
    }

    Reply register(String email, String password, String code) {
        return post("/v1/auth/register", null, Map.of("name", "New person", "email", email, "password", password, "inviteCode", code));
    }

    String demoBuilding() {
        return jdbc.queryForObject("""
                SELECT b.id::text FROM buildings b JOIN app_users u ON u.organization_id = b.organization_id
                WHERE u.email = 'landlord@rentledger.dev' ORDER BY b.created_at LIMIT 1""", String.class);
    }

    static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    /** One person, no meters: a full month costs RENT + 150,000 VND. */
    Map<String, Object> leaseRequest(String unit, long deposit) {
        return leaseRequest(demoBuilding(), unit, deposit);
    }

    Map<String, Object> leaseRequest(String building, String unit, long deposit) {
        Map<String, Object> body = new HashMap<>(Map.of(
                "buildingId", building, "unitCode", unit, "tenantName", "Tenant of " + unit, "occupants", 1,
                "monthlyRentVnd", RENT, "securityDepositVnd", deposit, "initialElecMeter", 0, "initialWaterMeter", 0));
        body.put("tenantPhone", "0900000000");
        return body;
    }

    String newLease(String landlord, String unit, long deposit) {
        return post("/v1/leases", landlord, leaseRequest(unit, deposit)).body().get("lease").get("id").asText();
    }

    Map<String, Object> invoiceRequest(String leaseId, String period) {
        return new HashMap<>(Map.of("leaseId", leaseId, "billingPeriod", period, "newElecMeter", 0, "newWaterMeter", 0));
    }

    JsonNode newInvoice(String staff, String leaseId, String period) {
        return post("/v1/invoices", staff, invoiceRequest(leaseId, period)).body().get("invoice");
    }

    Reply transfer(String txId, long amount, String memo) {
        return signed(mapper.createObjectNode().put("externalTxId", txId).put("bankCode", "MB").put("amountVnd", amount).put("memo", memo).toString());
    }

    Reply signed(String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-RentLedger-Signature", VietQrGenerator.computeHmacSha256(body, props.webhookSecret()));
        return exchange(HttpMethod.POST, "/v1/webhooks/bank", headers, body);
    }

    void overdue(String invoiceId, int days) {
        jdbc.update("UPDATE invoices SET due_date = (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date - ? WHERE id = ?::uuid", days, invoiceId);
    }

    static List<Integer> together(List<Callable<Reply>> calls) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(calls.size())) {
            CountDownLatch gate = new CountDownLatch(1);
            List<Future<Reply>> running = new ArrayList<>();
            for (Callable<Reply> call : calls) {
                running.add(pool.submit(() -> {
                    gate.await();
                    Thread.sleep(ThreadLocalRandom.current().nextInt(12));
                    return call.call();
                }));
            }
            gate.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Reply> f : running) statuses.add(f.get(30, TimeUnit.SECONDS).status());
            return statuses;
        }
    }

    JsonNode integrity(String staff) {
        return integrity(staff, demoBuilding());
    }

    JsonNode integrity(String staff, String building) {
        return get("/v1/buildings/" + building + "/ledger-integrity", staff).body();
    }
}
