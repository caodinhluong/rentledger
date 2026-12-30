package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rentledger.domain.VietQrGenerator;
import dev.rentledger.security.AuthService;
import dev.rentledger.service.ReconciliationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/** Two new landlords per test. The messages look like those in the documentation of SePay. */
class SepayIT extends ApiTestSupport {

    private static final String PASSWORD = "a password for this test";

    record House(String landlord, UUID organization, String building, String accountNo, String invoice, String reference, String connection, String key) {}

    @Autowired AuthService auth;
    @Autowired ReconciliationService reconciliation;
    private House mine;
    private House other;

    @BeforeEach
    void twoLandlords() {
        mine = newHouse();
        other = newHouse();
    }

    /** The other tests expect that there is one landlord. */
    @AfterEach
    void leave() {
        jdbc.update("UPDATE app_users SET closed_at = now() WHERE email LIKE '%@sepay.test'");
    }

    private House newHouse() {
        String email = unique("l").toLowerCase() + "@sepay.test";
        assertThat(auth.createLandlord(email, PASSWORD)).isTrue();
        String landlord = signIn(email, PASSWORD).body().get("accessToken").asText();
        String account = unique("ACC");
        String building = post("/v1/buildings", landlord, Map.of("name", "House " + account, "address", "1 Street", "bankBin", "970436",
                "bankName", "VCB", "bankAccountNo", account, "bankAccountName", "OWNER", "waterPriceVnd", 20_000, "serviceFeePerPersonVnd", 150_000))
                .body().get("building").get("id").asText();
        String lease = post("/v1/leases", landlord, leaseRequest(building, unique("S"), 0)).body().get("lease").get("id").asText();
        JsonNode invoice = newInvoice(landlord, lease, "2027-01");
        Reply connection = post("/v1/sepay-connection", landlord, null);
        assertThat(connection.status()).isEqualTo(201);
        return new House(landlord, jdbc.queryForObject("SELECT organization_id FROM app_users WHERE email = ?", UUID.class, email), building, account,
                invoice.get("id").asText(), invoice.get("referenceCode").asText(), connection.body().get("id").asText(), connection.body().get("secretKey").asText());
    }

    private static long newId() {
        return ThreadLocalRandom.current().nextLong(1_000_000, Long.MAX_VALUE);
    }

    private ObjectNode message(long id, String account, long amount, String content) {
        ObjectNode body = mapper.createObjectNode().put("id", id).put("gateway", "Vietcombank").put("transactionDate", "2027-01-05 11:08:33")
                .put("accountNumber", account).put("subAccount", "").put("content", content).put("transferType", "in")
                .put("description", "NGUYEN VAN A chuyen tien").put("transferAmount", amount).put("accumulated", 105_000_000).put("referenceCode", "FT24012345678");
        body.putNull("code");
        return body;
    }

    private Reply send(String connection, String key, String body) {
        String timestamp = "1720000000";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-SePay-Timestamp", timestamp);
        headers.set("X-SePay-Signature", VietQrGenerator.computeHmacSha256(timestamp + "." + body, key));
        return exchange(HttpMethod.POST, "/v1/webhooks/sepay/" + connection, headers, body);
    }

    private Reply send(House house, ObjectNode body) {
        return send(house.connection, house.key, body.toString());
    }

    private void assertAccepted(Reply reply) {
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body().toString()).isEqualTo("{\"success\":true}");
    }

    private long paid(House house) {
        return get("/v1/invoices/" + house.invoice, house.landlord).body().get("invoice").get("paidAmountVnd").asLong();
    }

    private JsonNode queue(House house) {
        return get("/v1/webhooks/unmatched", house.landlord).body().get("events");
    }

    private void assertLedgerAgrees(House house) {
        JsonNode integrity = integrity(house.landlord, house.building);
        assertThat(integrity.toString()).doesNotContain("false").contains("true");
    }

    @Test
    void aTransferPaysItsInvoiceOnceHoweverOftenItComes() throws Exception {
        ObjectNode transfer = message(newId(), mine.accountNo, 100_000, "MBVCB.123." + mine.reference + ".Tiền nhà tháng 1");
        assertThat(together(Collections.nCopies(8, () -> send(mine, transfer)))).containsOnly(200);
        assertAccepted(send(mine, transfer));
        assertThat(paid(mine)).isEqualTo(100_000);
        JsonNode event = get("/v1/invoices/" + mine.invoice + "/transfers", mine.landlord).body().get("events").get(0);
        assertThat(event.get("bankCode").asText()).isEqualTo("Vietcombank");
        assertThat(event.get("rawMemo").asText()).endsWith("Tiền nhà tháng 1");
        assertLedgerAgrees(mine);
    }

    @Test
    void theQrCodeMayNameTheVirtualAccount() {
        assertAccepted(send(mine, message(newId(), "1017588888", 70_000, mine.reference).put("subAccount", mine.accountNo.toLowerCase())));
        assertAccepted(send(mine, message(newId(), mine.accountNo, 30_000, mine.reference).put("subAccount", "TKPABC")));
        assertThat(paid(mine)).isEqualTo(100_000);
    }

    @Test
    void moneyThatLeavesAndTestMessagesAreNotBooked() {
        assertAccepted(send(mine, message(newId(), mine.accountNo, 50_000, mine.reference).put("transferType", "out")));
        assertAccepted(send(mine, message(0, mine.accountNo, 50_000, mine.reference)));
        assertAccepted(send(mine, message(newId(), mine.accountNo, 0, mine.reference)));
        assertThat(paid(mine)).isZero();
        assertThat(queue(mine)).isEmpty();
        assertThat(get("/v1/sepay-connection", mine.landlord).body().get("connection").get("lastMessageAt").asText()).startsWith("20");
        assertThat(get("/v1/sepay-connection", other.landlord).body().get("connection").get("lastMessageAt").isNull()).isTrue();
    }

    @Test
    void aLongNameOfTheBankDoesNotStopAPayment() {
        assertAccepted(send(mine, message(newId(), mine.accountNo, 10_000, mine.reference).put("gateway", "B".repeat(300))));
        assertThat(paid(mine)).isEqualTo(10_000);
    }

    /** For example an invented one of a test, or the private account of the landlord. */
    @Test
    void anAccountOfNoBuildingWaitsOutsideTheLedger() {
        assertAccepted(send(mine, message(newId(), "1017588888", 50_000, mine.reference)));
        assertThat(paid(mine)).isZero();
        assertThat(queue(mine)).hasSize(1);
        assertThat(queue(mine).get(0).get("accountNo").asText()).isEqualTo("1017588888");
        assertThat(queue(mine).get(0).get("buildingId").isNull()).isTrue();
        assertLedgerAgrees(mine);
        String event = queue(mine).get(0).get("id").asText();
        assertThat(post("/v1/webhooks/" + event + "/manual-match", mine.landlord, Map.of("invoiceId", mine.invoice)).status()).isEqualTo(200);
        assertThat(paid(mine)).isEqualTo(50_000);
        assertLedgerAgrees(mine);
    }

    /** Whoever has a key can sign anything with it. */
    @Test
    void aLandlordCannotTouchTheMoneyOfAnother() {
        long id = newId();
        for (String account : List.of(other.accountNo, mine.accountNo, "1017588888")) {
            assertAccepted(send(mine, message(newId(), account, 10_000, other.reference)));
        }
        reconciliation.reconcileReportedTransfer(new ReconciliationService.BankWebhookPayload(unique("NOACC"), "MB", 10_000, other.reference, null), mine.organization);
        assertAccepted(send(mine, message(id, other.accountNo, 10_000, "takes the number of a transfer of somebody else")));
        assertThat(paid(other)).isZero();
        assertThat(queue(other)).isEmpty();
        assertThat(queue(mine)).hasSize(5);

        assertAccepted(send(other, message(id, other.accountNo, 20_000, other.reference)));
        assertThat(paid(other)).isEqualTo(20_000);
        assertLedgerAgrees(mine);
        assertLedgerAgrees(other);
    }

    @Test
    void onlyTheKeyOfThisConnectionOpensIt() {
        ObjectNode transfer = message(newId(), mine.accountNo, 10_000, mine.reference);
        assertThat(send(mine.connection, other.key, transfer.toString()).status()).isEqualTo(401);
        assertThat(send(mine.connection, props.webhookSecret(), transfer.toString()).status()).isEqualTo(401);
        assertThat(post("/v1/webhooks/sepay/" + mine.connection, null, transfer.toString()).status()).isEqualTo(401);
        assertThat(send(UUID.randomUUID().toString(), mine.key, transfer.toString()).status()).isEqualTo(404);

        JsonNode renewed = post("/v1/sepay-connection", mine.landlord, null).body();
        assertThat(send(mine, transfer).status()).isEqualTo(404);
        assertThat(paid(mine)).isZero();
        assertAccepted(send(renewed.get("id").asText(), renewed.get("secretKey").asText(), transfer.toString()));
        assertThat(paid(mine)).isEqualTo(10_000);

        assertThat(call(HttpMethod.DELETE, "/v1/sepay-connection", mine.landlord, null).status()).isEqualTo(204);
        assertThat(send(renewed.get("id").asText(), renewed.get("secretKey").asText(), transfer.toString()).status()).isEqualTo(404);
        assertThat(get("/v1/sepay-connection", mine.landlord).body().get("connection").isNull()).isTrue();
    }

    @Test
    void theKeyIsShownOnceAndOnlyToTheLandlord() {
        assertThat(mine.key).matches("[0-9a-f]{32}").isNotEqualTo(other.key);
        assertThat(get("/v1/sepay-connection", mine.landlord).body().toString()).contains(mine.connection).doesNotContain(mine.key);
        assertThat(get("/v1/audit-logs", mine.landlord).body().toString()).contains("sepay.connected").doesNotContain(mine.key);
        for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.DELETE)) {
            assertThat(call(method, "/v1/sepay-connection", login("accountant"), null).status()).isEqualTo(403);
            assertThat(call(method, "/v1/sepay-connection", null, null).status()).isEqualTo(401);
        }
    }

    @Test
    void whatIsNotATransferIsRefused() {
        for (String body : List.of("null", "[]", "id=1&transferAmount=5", "{\"id\":1}",
                message(newId(), mine.accountNo, 10_000, "x").put("transferType", "IN").toString(),
                message(newId(), mine.accountNo, -5, "x").toString(),
                message(newId(), " ", 10_000, mine.reference).toString())) {
            assertThat(send(mine.connection, mine.key, body).status()).as(body).isEqualTo(400);
        }
        assertThat(queue(mine)).isEmpty();
    }
}
