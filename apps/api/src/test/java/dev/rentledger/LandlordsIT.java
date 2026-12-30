package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rentledger.security.AuthService;
import dev.rentledger.service.ReconciliationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Two landlords on one server: the one of the demo, and a new one per test. */
class LandlordsIT extends ApiTestSupport {

    private static final String PASSWORD = "a password for this test";

    record House(String landlord, String email, String building, String accountNo, String lease, String invoice, String reference) {}

    @Autowired AuthService auth;
    @Autowired ReconciliationService reconciliation;
    @Autowired TransactionTemplate transaction;
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping endpoints;

    /** The other tests expect that there is one landlord. */
    @AfterEach
    void leave() {
        background.shutdown();
        jdbc.update("UPDATE app_users SET closed_at = now() WHERE email LIKE '%@landlords.test'");
    }

    private static Map<String, Object> building(String accountNo) {
        return new HashMap<>(Map.of("name", "House " + accountNo, "address", "1 Street", "bankBin", "970436", "bankName", "VCB",
                "bankAccountNo", accountNo, "bankAccountName", "OTHER", "waterPriceVnd", 20_000, "serviceFeePerPersonVnd", 150_000));
    }

    private String newLandlord(String email) {
        assertThat(auth.createLandlord(email, PASSWORD)).isTrue();
        return signIn(email, PASSWORD).body().get("accessToken").asText();
    }

    private House newHouse() {
        String email = unique("l").toLowerCase() + "@landlords.test";
        String landlord = newLandlord(email);
        String account = unique("ACC");
        String building = post("/v1/buildings", landlord, building(account)).body().get("building").get("id").asText();
        String lease = leaseIn(landlord, building);
        JsonNode invoice = newInvoice(landlord, lease, "2027-01");
        return new House(landlord, email, building, account, lease, invoice.get("id").asText(), invoice.get("referenceCode").asText());
    }

    private String leaseIn(String landlord, String building) {
        return post("/v1/leases", landlord, leaseRequest(building, unique("L"), 1_000_000)).body().get("lease").get("id").asText();
    }

    private Reply transferTo(Object accountNo, String tx, long amount, String memo) {
        ObjectNode body = mapper.createObjectNode().put("externalTxId", tx).put("bankCode", "MB").put("amountVnd", amount).put("memo", memo);
        return signed(body.putPOJO("accountNo", accountNo).toString());
    }

    private String eventOf(String tx) {
        return jdbc.queryForObject("SELECT id::text FROM bank_webhook_events WHERE external_tx_id = ?", String.class, tx);
    }

    private List<String> queueOf(String staff) {
        return get("/v1/webhooks/unmatched", staff).body().get("events").findValuesAsText("externalTxId");
    }

    private void assertNotFound(Reply reply, String what) {
        assertThat(reply.status()).as(what).isEqualTo(404);
        assertThat(reply.body().get("error").asText()).as(what).endsWith(" not found");
    }

    /** Goes through what the application really serves, so that a new endpoint without the check fails here. */
    @Test
    void noEndpointReachesARecordOfAnotherLandlord() {
        House other = newHouse();
        String accountant = register(unique("a").toLowerCase() + "@landlords.test", PASSWORD, invite(other.landlord, "ACCOUNTANT", null)).body().get("user").get("id").asText();
        String waiting = unique("WAIT");
        transferTo(other.accountNo, waiting, 5_000, "no code");
        Map<String, String> ids = Map.of("buildings", other.building, "leases", other.lease, "invoices", other.invoice,
                "webhooks", eventOf(waiting), "accounts", accountant);
        String mine = newLease(login("landlord"), unique("L"), 0);
        Map<String, Object> bodies = Map.of(
                "PUT /v1/buildings/{id}", building(unique("ACC")),
                "PUT /v1/leases/{id}", Map.of("tenantName", "Taken", "occupants", 1, "monthlyRentVnd", 1, "securityDepositVnd", 0,
                        "lastElecMeter", 0, "lastWaterMeter", 0, "version", 0, "reason", "x"),
                "POST /v1/buildings/{id}/batch-bill", Map.of("billingPeriod", "2027-02", "entries", List.of(Map.of("leaseId", other.lease, "newElecMeter", 0, "newWaterMeter", 0))),
                "POST /v1/leases/{id}/settle-deposit", Map.of("damageFeeVnd", 0),
                "POST /v1/leases/{id}/repay-credit", Map.of("amountVnd", 1),
                "POST /v1/webhooks/{id}/manual-match", Map.of("invoiceId", newInvoice(login("landlord"), mine, "2027-01").get("id").asText()),
                "POST /v1/webhooks/{id}/return", Map.of("reason", "x"),
                "POST /v1/webhooks/{id}/undo-match", Map.of("reason", "x"),
                "POST /v1/webhooks/sepay/{id}", Map.of("id", 1));

        String before = get("/v1/buildings/" + other.building + "/overview", other.landlord).body().toString();
        List<String> called = new ArrayList<>();
        endpoints.getHandlerMethods().keySet().forEach(mapping -> {
            for (String pattern : mapping.getPatternValues()) {
                if (!pattern.contains("{")) continue;
                String method = mapping.getMethodsCondition().getMethods().iterator().next().name();
                String endpoint = method + " " + pattern;
                String path = pattern.replace("{id}", ids.get(pattern.split("/")[2]));
                assertNotFound(call(HttpMethod.valueOf(method), path, login("landlord"), bodies.get(endpoint)), endpoint);
                called.add(endpoint);
            }
        });
        assertThat(called).containsAll(bodies.keySet()).hasSizeGreaterThanOrEqualTo(20);
        assertThat(get("/v1/buildings/" + other.building + "/overview", other.landlord).body().toString()).isEqualTo(before);
    }

    @Test
    void noRequestNamesARecordOfAnotherLandlord() {
        House other = newHouse();
        String landlord = login("landlord");
        String waiting = unique("WAIT");
        transferTo(jdbc.queryForObject("SELECT bank_account_no FROM buildings WHERE id = ?::uuid", String.class, demoBuilding()), waiting, 5_000, "no code");

        assertNotFound(post("/v1/leases", landlord, leaseRequest(other.building, unique("L"), 0)), "a lease in their building");
        assertNotFound(post("/v1/invoices", landlord, invoiceRequest(other.lease, "2027-02")), "an invoice for their lease");
        assertNotFound(post("/v1/buildings/" + demoBuilding() + "/batch-bill", landlord,
                Map.of("billingPeriod", "2027-02", "entries", List.of(Map.of("leaseId", other.lease, "newElecMeter", 0, "newWaterMeter", 0)))), "a batch with their lease");
        assertNotFound(post("/v1/invitations", landlord, Map.of("role", "TENANT", "leaseId", other.lease)), "a view into their lease");
        assertNotFound(post("/v1/webhooks/" + eventOf(waiting) + "/manual-match", landlord, Map.of("invoiceId", other.invoice)), "money for their invoice");
        assertNotFound(get("/v1/invoices/" + other.invoice, login("tenant")), "their invoice for a tenant of ours");
    }

    @Test
    void everyListHoldsOnlyWhatBelongsToTheLandlord() {
        House other = newHouse();
        String waiting = unique("WAIT");
        transferTo(other.accountNo, waiting, 5_000, "no code");

        assertThat(get("/v1/buildings", other.landlord).body().get("buildings").findValuesAsText("id")).containsExactly(other.building);
        assertThat(get("/v1/buildings", login("landlord")).body().get("buildings").findValuesAsText("id")).contains(demoBuilding()).doesNotContain(other.building);
        assertThat(get("/v1/accounts", other.landlord).body().get("accounts").findValuesAsText("email")).containsExactly(other.email);
        assertThat(get("/v1/accounts", login("landlord")).body().get("accounts").findValuesAsText("email")).doesNotContain(other.email);
        assertThat(get("/v1/audit-logs", other.landlord).body().get("logs").findValuesAsText("actorEmail")).isNotEmpty().containsOnly(other.email);
        assertThat(get("/v1/audit-logs", login("accountant")).body().get("logs").findValuesAsText("actorEmail")).doesNotContain(other.email);

        JsonNode theirs = get("/v1/buildings/" + other.building + "/overview", other.landlord).body();
        assertThat(theirs.get("webhooks").findValuesAsText("externalTxId")).containsExactly(waiting);
        assertThat(theirs.get("kpi").get("unmatchedCount").asInt()).isEqualTo(1);
        JsonNode ours = get("/v1/buildings/" + demoBuilding() + "/overview", login("landlord")).body();
        assertThat(ours.get("webhooks").findValuesAsText("externalTxId")).doesNotContain(waiting);
        assertThat(ours.get("unmatchedWebhooks").findValuesAsText("externalTxId")).doesNotContain(waiting);
        assertThat(queueOf(other.landlord)).containsExactly(waiting);
    }

    /** Whoever has an account here could otherwise pay the rent to themselves. */
    @Test
    void moneyOfOneLandlordPaysNoInvoiceOfAnother() {
        House payer = newHouse();
        House other = newHouse();
        String tx = unique("SELF");
        assertThat(transferTo(payer.accountNo, tx, 3_150_000, "rent " + other.reference).body().get("outcome").asText()).isEqualTo("UNMATCHED");
        assertThat(queueOf(payer.landlord)).containsExactly(tx);
        assertThat(queueOf(other.landlord)).isEmpty();
        assertThat(get("/v1/invoices/" + other.invoice, other.landlord).body().get("invoice").get("paidAmountVnd").asLong()).isZero();

        assertThat(transferTo(other.accountNo, unique("OK"), 1_000_000, "rent " + other.reference).body().get("outcome").asText()).isEqualTo("RECONCILED_PARTIAL");
        assertThat(transfer(unique("OK"), 1_000_000, "rent " + other.reference).body().get("outcome").asText()).as("without an account").isEqualTo("RECONCILED_PARTIAL");
        for (House h : List.of(payer, other)) assertThat(integrity(h.landlord, h.building).get("ok").asBoolean()).isTrue();
    }

    /** The bank may write a number in another way. The money must not pay by itself, and must not get lost either. */
    @Test
    void moneyToAnUnknownAccountWaitsForTheLandlordOfTheInvoice() {
        House other = newHouse();
        String tx = unique("ODD");
        assertThat(transferTo("00\0" + other.accountNo, tx, 5_000, "rent " + other.reference).body().get("outcome").asText()).isEqualTo("UNMATCHED");
        JsonNode event = get("/v1/webhooks/unmatched", other.landlord).body().get("events").get(0);
        assertThat(event.get("externalTxId").asText()).isEqualTo(tx);
        assertThat(event.get("accountNo").asText()).isEqualTo("00" + other.accountNo);
        assertThat(event.get("buildingId").isNull()).as("in no ledger yet").isTrue();
        assertThat(integrity(other.landlord, other.building).get("ok").asBoolean()).isTrue();
        assertThat(post("/v1/webhooks/" + eventOf(tx) + "/manual-match", other.landlord, Map.of("invoiceId", other.invoice)).status()).isEqualTo(200);
        assertThat(integrity(other.landlord, other.building).get("ok").asBoolean()).isTrue();
    }

    @Test
    void anAccountStaysWithItsLandlordAfterAChange() {
        House other = newHouse();
        House greedy = newHouse();
        assertThat(call(HttpMethod.PUT, "/v1/buildings/" + other.building, other.landlord, building(unique("ACC"))).status()).isEqualTo(200);
        assertThat(post("/v1/buildings", greedy.landlord, building(other.accountNo.toLowerCase())).status()).isEqualTo(409);
        assertThat(transferTo(other.accountNo, unique("OLD"), 1_000_000, "rent " + other.reference).body().get("outcome").asText()).isEqualTo("RECONCILED_PARTIAL");
        String uncoded = unique("OLD");
        transferTo(other.accountNo.toLowerCase(), uncoded, 1_000_000, "rent");
        assertThat(queueOf(other.landlord)).containsExactly(uncoded);
        assertThat(integrity(other.landlord, other.building).get("ok").asBoolean()).isTrue();
    }

    @Test
    void moneyThatNobodyRecognisesIsShownToNobodyUntilSomebodyHasTheAccount() {
        House other = newHouse();
        String account = unique("ACC");
        String lost = unique("LOST");
        assertThat(transferTo(account, lost, 5_000, "no code").body().get("outcome").asText()).isEqualTo("UNMATCHED");
        for (String landlord : List.of(other.landlord, login("landlord"))) {
            assertThat(queueOf(landlord)).doesNotContain(lost);
            assertNotFound(post("/v1/webhooks/" + eventOf(lost) + "/manual-match", landlord, Map.of("invoiceId", other.invoice)), "a transfer of nobody");
        }
        assertThat(post("/v1/buildings", other.landlord, building(account)).status()).isEqualTo(201);
        assertThat(queueOf(other.landlord)).containsExactly(lost);
        assertThat(post("/v1/webhooks/" + eventOf(lost) + "/manual-match", other.landlord, Map.of("invoiceId", other.invoice)).status()).isEqualTo(200);
        assertThat(integrity(other.landlord, other.building).get("ok").asBoolean()).isTrue();

        String newcomer = newLandlord(unique("l").toLowerCase() + "@landlords.test");
        jdbc.update("UPDATE app_users SET closed_at = now() WHERE email = ?", other.email);
        String theirs = unique("NEW");
        String theirAccount = unique("ACC");
        transferTo(theirAccount, theirs, 5_000, "no code");
        assertThat(queueOf(login("landlord"))).as("money for somebody without a building").doesNotContain(theirs);
        assertThat(post("/v1/buildings", newcomer, building(theirAccount)).status()).isEqualTo(201);
        assertThat(queueOf(newcomer)).containsExactly(theirs);

        leave();
        String single = unique("ONE");
        transferTo(unique("ACC"), single, 5_000, "no code");
        assertThat(queueOf(login("landlord"))).as("the only landlord").contains(single);
    }

    @Test
    void moneyThatArrivesWhileSomebodyEntersTheAccountIsNotLost() throws Exception {
        String landlord = newLandlord(unique("l").toLowerCase() + "@landlords.test");
        String account = unique("ACC");
        String tx = unique("RACE");
        Future<Reply> created = transaction.execute(s -> {
            reconciliation.reconcileBankTransfer(new ReconciliationService.BankWebhookPayload(tx, "MB", 5_000, "no code", account));
            Future<Reply> saving = background.submit(() -> post("/v1/buildings", landlord, building(account)));
            assertThatThrownBy(() -> saving.get(1, TimeUnit.SECONDS)).as("waits for the transfer").isInstanceOf(TimeoutException.class);
            return saving;
        });
        assertThat(created.get(20, TimeUnit.SECONDS).status()).isEqualTo(201);
        assertThat(queueOf(landlord)).containsExactly(tx);
    }

    /** What the README tells whoever runs the server to do after somebody entered the account of somebody else. */
    @Test
    void anAccountAndItsMoneyCanBeHandedToItsRealOwner() {
        House real = newHouse();
        House wrong = newHouse();
        String account = unique("ACC");
        assertThat(call(HttpMethod.PUT, "/v1/buildings/" + wrong.building, wrong.landlord, building(account)).status()).isEqualTo(200);
        String tx = unique("HAND");
        transferTo(account, tx, 5_000, "rent " + real.reference);
        assertThat(post("/v1/webhooks/" + eventOf(tx) + "/return", wrong.landlord, Map.of("reason", "not our account")).status()).isEqualTo(200);

        jdbc.update("UPDATE bank_accounts SET organization_id = (SELECT organization_id FROM app_users WHERE email = ?) WHERE account_no = upper(?)", real.email, account);
        jdbc.update("""
                UPDATE bank_webhook_events SET outcome = 'UNMATCHED', building_id = NULL, manually_matched_by = NULL, matched_at = NULL,
                  organization_id = (SELECT organization_id FROM app_users WHERE email = ?)
                WHERE upper(account_no) = upper(?) AND outcome = 'RETURNED'""", real.email, account);
        assertThat(queueOf(wrong.landlord)).isEmpty();
        assertThat(queueOf(real.landlord)).containsExactly(tx);
        assertThat(post("/v1/webhooks/" + eventOf(tx) + "/manual-match", real.landlord, Map.of("invoiceId", real.invoice)).status()).isEqualTo(200);
        for (House h : List.of(real, wrong)) assertThat(integrity(h.landlord, h.building).get("ok").asBoolean()).isTrue();
        assertThat(call(HttpMethod.PUT, "/v1/buildings/" + real.building, real.landlord, building(account)).status()).isEqualTo(200);
    }

    @Test
    void twoLandlordsCannotHaveTheSameAccount() throws Exception {
        House one = newHouse();
        House two = newHouse();
        Reply taken = post("/v1/buildings", two.landlord, building(one.accountNo));
        assertThat(taken.status()).isEqualTo(409);
        assertThat(call(HttpMethod.PUT, "/v1/buildings/" + two.building, two.landlord, building(one.accountNo)).status()).isEqualTo(409);
        assertThat(post("/v1/buildings", one.landlord, building(one.accountNo)).status()).as("a second house of the same landlord").isEqualTo(201);
        for (int i = 0; i < 5; i++) {
            Map<String, Object> wanted = building(unique("ACC"));
            assertThat(together(List.of(() -> post("/v1/buildings", one.landlord, wanted), () -> post("/v1/buildings", two.landlord, wanted))))
                    .containsExactlyInAnyOrder(201, 409);
        }
    }

    @Test
    void aTenantWhoMovesTakesTheAccountAlong() {
        House other = newHouse();
        String landlord = login("landlord");
        String email = unique("t").toLowerCase() + "@example.test";
        JsonNode tenant = register(email, PASSWORD, invite(landlord, "TENANT", newLease(landlord, unique("L"), 0))).body();
        String id = tenant.get("user").get("id").asText();
        String code = post("/v1/accounts/" + id + "/reset-code", landlord, null).body().get("code").asText();

        String token = tenant.get("accessToken").asText();
        String elsewhere = signIn(email, PASSWORD).body().get("accessToken").asText();
        assertThat(post("/v1/auth/redeem", token, Map.of("inviteCode", invite(other.landlord, "TENANT", other.lease))).status()).isEqualTo(200);
        assertThat(get("/v1/buildings", token).body().get("buildings").findValuesAsText("id")).containsExactly(other.building);
        assertThat(get("/v1/auth/me", elsewhere).status()).as("every other window").isEqualTo(401);
        assertThat(post("/v1/auth/reset-password", null, Map.of("resetCode", code, "newPassword", "another password")).status()).as("the code of the landlord before").isEqualTo(400);
        for (String action : List.of("close", "reset-code")) assertNotFound(post("/v1/accounts/" + id + "/" + action, landlord, null), action);
        assertThat(get("/v1/accounts", other.landlord).body().get("accounts").findValuesAsText("email")).contains(email);
        assertThat(get("/v1/audit-logs", landlord).body().get("logs").findValuesAsText("action")).contains("account.moved");
        assertThat(get("/v1/audit-logs", other.landlord).body().get("logs").findValuesAsText("action")).contains("invitation.used").doesNotContain("account.moved");
    }

    @Test
    void aNewLandlordStartsWithNothing() {
        String email = unique("l").toLowerCase() + "@landlords.test";
        String landlord = newLandlord(email);
        assertThat(auth.createLandlord(email, PASSWORD)).as("the same address at the next start").isFalse();
        assertThatThrownBy(() -> auth.createLandlord("accountant@rentledger.dev", PASSWORD)).isInstanceOf(IllegalStateException.class);
        assertThat(get("/v1/buildings", landlord).body().get("buildings")).isEmpty();
        assertThat(get("/v1/audit-logs", landlord).body().get("logs")).isEmpty();
        assertNotFound(get("/v1/buildings/" + UUID.randomUUID() + "/ledger-integrity", landlord), "no building at all");
    }
}
