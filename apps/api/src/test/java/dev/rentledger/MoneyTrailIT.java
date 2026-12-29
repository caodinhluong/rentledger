package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rentledger.domain.VietQrGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Every dong that arrives or leaves is in the ledger, and an invoice says when and where to pay. */
class MoneyTrailIT extends ApiTestSupport {

    @Autowired TransactionTemplate tx;

    private final Map<String, Object> house = new HashMap<>(Map.of(
            "name", "House", "address", "1 Street", "bankBin", "970436", "bankName", "VCB", "bankAccountNo", "0011223344",
            "bankAccountName", "OWNER", "waterPriceVnd", 20_000, "serviceFeePerPersonVnd", 150_000));

    private String newBuilding(String landlord, String account) {
        house.put("name", unique("House "));
        house.put("bankAccountNo", account);
        return post("/v1/buildings", landlord, house).body().get("building").get("id").asText();
    }

    private String leaseIn(String landlord, String building, long deposit) {
        Map<String, Object> body = leaseRequest(unique("T"), deposit);
        body.put("buildingId", building);
        return post("/v1/leases", landlord, body).body().get("lease").get("id").asText();
    }

    private long balance(String staff, String building, String account) {
        for (JsonNode a : get("/v1/buildings/" + building + "/trial-balance", staff).body().get("accounts")) {
            if (a.get("accountCode").asText().equals(account)) return a.get("netBalance").asLong();
        }
        return 0L;
    }

    private void assertSound(String staff, String... buildings) {
        for (String b : buildings) assertThat(integrity(staff, b).get("ok").asBoolean()).as("%s", integrity(staff, b)).isTrue();
    }

    /** A transfer without a code, and the id of its record. */
    private String waiting(String account, long amount) {
        String tx = unique("WAIT");
        String body = mapper.createObjectNode().put("externalTxId", tx).put("amountVnd", amount).put("memo", "tien phong").put("accountNo", account).toString();
        assertThat(signed(body).body().get("outcome").asText()).isEqualTo("UNMATCHED");
        return jdbc.queryForObject("SELECT id::text FROM bank_webhook_events WHERE external_tx_id = ?", String.class, tx);
    }

    @Test
    void aTransferWithoutACodeIsInTheLedgerFromTheFirstMoment() {
        String landlord = login("landlord");
        String account = unique("ACC");
        String building = newBuilding(landlord, account);
        String event = waiting(account, 4_000_000L);
        assertThat(balance(landlord, building, "1100")).isEqualTo(4_000_000L);
        assertThat(balance(landlord, building, "2190")).isEqualTo(4_000_000L);
        assertSound(landlord, building);

        String invoice = newInvoice(landlord, leaseIn(landlord, building, 0), "2027-01").get("id").asText();
        assertThat(post("/v1/webhooks/" + event + "/manual-match", landlord, Map.of("invoiceId", invoice)).status()).isEqualTo(200);
        assertThat(balance(landlord, building, "1100")).as("the same money, counted once").isEqualTo(4_000_000L);
        assertThat(balance(landlord, building, "2190")).isZero();
        assertThat(balance(landlord, building, "2100")).isEqualTo(4_000_000L - RENT - 150_000L);
        assertSound(landlord, building);
    }

    @Test
    void anOddAccountNumberDoesNotStopAPayment() {
        String landlord = login("landlord");
        for (String account : List.of("\"" + "9".repeat(80) + "\"", "{\"no\":\"1\"}", "[\"1\"]", "123", "null")) {
            String ref = newInvoice(landlord, newLease(landlord, unique("H"), 0), "2027-01").get("referenceCode").asText();
            Reply paid = signed("{\"externalTxId\":\"%s\",\"amountVnd\":1000,\"memo\":\"%s\",\"accountNo\":%s}".formatted(unique("ODD"), ref, account));
            assertThat(paid.status()).as(account).isEqualTo(200);
            assertThat(paid.body().get("outcome").asText()).as(account).isEqualTo("RECONCILED_PARTIAL");
        }
    }

    @Test
    void matchingMovesTheMoneyToTheBuildingOfTheInvoice() {
        String landlord = login("landlord");
        String first = unique("ACC");
        String guessed = newBuilding(landlord, first);
        String right = newBuilding(landlord, unique("ACC"));
        String event = waiting(first, 1_000_000L);
        String invoice = newInvoice(landlord, leaseIn(landlord, right, 0), "2027-01").get("id").asText();
        assertThat(post("/v1/webhooks/" + event + "/manual-match", landlord, Map.of("invoiceId", invoice)).status()).isEqualTo(200);
        assertThat(balance(landlord, guessed, "1100")).isZero();
        assertThat(balance(landlord, guessed, "2190")).isZero();
        assertThat(balance(landlord, right, "1100")).isEqualTo(1_000_000L);
        assertSound(landlord, guessed, right);
    }

    private Reply undo(String staff, String event) {
        return post("/v1/webhooks/" + event + "/undo-match", staff, Map.of("reason", "other tenant"));
    }

    private JsonNode invoice(String staff, String id) {
        return get("/v1/invoices/" + id, staff).body().get("invoice");
    }

    @Test
    void aMatchCanBeUndoneAndTheMoneyWaitsAgain() {
        String landlord = login("landlord");
        String first = unique("ACC");
        String guessed = newBuilding(landlord, first);
        String right = newBuilding(landlord, unique("ACC"));
        String lease = leaseIn(landlord, right, 0);
        JsonNode wrong = newInvoice(landlord, lease, "2027-01");
        String id = wrong.get("id").asText();
        transfer(unique("PART"), 50_000L, wrong.get("referenceCode").asText());
        String event = waiting(first, 4_000_000L);
        assertThat(undo(landlord, event).status()).as("not matched yet").isEqualTo(409);
        post("/v1/webhooks/" + event + "/manual-match", landlord, Map.of("invoiceId", id));
        assertThat(invoice(landlord, id).get("status").asText()).isEqualTo("PAID");
        assertThat(get("/v1/invoices/" + id + "/transfers", landlord).body().get("events")).hasSize(2);
        assertThat(get("/v1/invoices/" + id + "/transfers", login("tenant")).status()).isEqualTo(403);

        assertThat(undo(login("accountant"), event).status()).isEqualTo(403);
        assertThat(post("/v1/webhooks/" + event + "/undo-match", landlord, Map.of("reason", " ")).status()).isEqualTo(400);
        JsonNode undone = undo(landlord, event).body().get("event");
        assertThat(undone.get("outcome").asText()).isEqualTo("UNMATCHED");
        assertThat(undone.get("extractedRefCode").isNull()).isTrue();
        JsonNode open = invoice(landlord, id);
        assertThat(open.get("status").asText()).isEqualTo("PARTIALLY_PAID");
        assertThat(open.get("paidAt").isNull()).isTrue();
        assertThat(open.get("amountDueVnd").asLong()).isEqualTo(RENT + 100_000L);
        assertThat(VietQrGenerator.verifyCrc(open.get("vietqrPayload").asText())).isTrue();
        assertThat(open.get("vietqrPayload").asText()).contains("3100000").isNotEqualTo(wrong.get("vietqrPayload").asText());
        assertThat(balance(landlord, right, "2190")).as("it waits where it was").isEqualTo(4_000_000L);
        assertThat(balance(landlord, right, "2100")).isZero();
        assertThat(balance(landlord, guessed, "1100")).isZero();
        assertSound(landlord, guessed, right);
        assertThat(undo(landlord, event).status()).isEqualTo(409);

        String other = newInvoice(landlord, leaseIn(landlord, guessed, 0), "2027-01").get("id").asText();
        assertThat(post("/v1/webhooks/" + event + "/manual-match", landlord, Map.of("invoiceId", other)).status()).isEqualTo(200);
        assertThat(balance(landlord, guessed, "1100")).isEqualTo(4_000_000L);
        assertSound(landlord, guessed, right);
    }

    @Test
    void aTransferWithTheCodeOfSomebodyElseCanBeUndoneToo() {
        String landlord = login("landlord");
        String building = newBuilding(landlord, unique("ACC"));
        String lease = leaseIn(landlord, building, 5_000_000L);
        JsonNode bill = newInvoice(landlord, lease, "2027-01");
        String tx = unique("WRONG");
        long all = bill.get("totalAmountVnd").asLong();
        transfer(tx, all, bill.get("referenceCode").asText());
        post("/v1/leases/" + lease + "/settle-deposit", landlord, Map.of("damageFeeVnd", 0));
        String event = jdbc.queryForObject("SELECT id::text FROM bank_webhook_events WHERE external_tx_id = ?", String.class, tx);

        JsonNode undone = undo(landlord, event).body().get("event");
        assertThat(undone.get("extractedRefCode").asText()).as("what the sender wrote").isEqualTo(bill.get("referenceCode").asText());
        assertThat(invoice(landlord, bill.get("id").asText()).get("status").asText()).isEqualTo("UNPAID");
        assertThat(balance(landlord, building, "1200")).as("the tenant who left owes it").isEqualTo(all);
        assertSound(landlord, building);
        JsonNode again = transfer(tx, all, bill.get("referenceCode").asText()).body();
        assertThat(again.get("deduplicated").asBoolean()).isTrue();
        assertThat(invoice(landlord, bill.get("id").asText()).get("status").asText()).isEqualTo("UNPAID");
    }

    @Test
    void creditThatIsGoneKeepsTheMatchAndRacesCountOnce() throws Exception {
        String landlord = login("landlord");
        String account = unique("ACC");
        String building = newBuilding(landlord, account);
        String lease = leaseIn(landlord, building, 0);
        String id = newInvoice(landlord, lease, "2027-01").get("id").asText();
        String spent = waiting(account, RENT + 150_000L + 700_000L);
        post("/v1/webhooks/" + spent + "/manual-match", landlord, Map.of("invoiceId", id));
        post("/v1/leases/" + lease + "/repay-credit", landlord, Map.of("amountVnd", 1));
        assertThat(undo(landlord, spent).status()).isEqualTo(409);
        assertThat(invoice(landlord, id).get("status").asText()).isEqualTo("PAID");
        assertSound(landlord, building);

        for (int round = 0; round < 8; round++) {
            String next = waiting(account, 10_000L); // all of it becomes credit
            String match = "/v1/webhooks/" + next + "/manual-match";
            post(match, landlord, Map.of("invoiceId", id));
            long credit = balance(landlord, building, "2100");
            List<Integer> replies = together(List.of(
                    () -> undo(landlord, next), () -> undo(landlord, next),
                    () -> post("/v1/leases/" + lease + "/repay-credit", landlord, Map.of("amountVnd", credit))));
            assertThat(replies).containsExactlyInAnyOrder(200, 409, 409);
            assertSound(landlord, building);
            if (balance(landlord, building, "2100") == 0L) continue; // paid back first
            assertThat(balance(landlord, building, "2100")).isEqualTo(credit - 10_000L);
        }
    }

    @Test
    void moneyThatPaysForNothingLeavesTheLedgerOnceAndWithAReason() throws Exception {
        String landlord = login("landlord");
        String account = unique("ACC");
        String building = newBuilding(landlord, account);
        String invoice = newInvoice(landlord, leaseIn(landlord, building, 0), "2027-01").get("id").asText();
        String event = waiting(account, 500_000L);
        String path = "/v1/webhooks/" + event + "/return";
        assertThat(post(path, login("accountant"), Map.of("reason", "x")).status()).isEqualTo(403);
        assertThat(post(path, landlord, Map.of("reason", " ")).status()).isEqualTo(400);
        assertThat(post(path, landlord, Map.of("reason", "sent back")).body().get("event").get("outcome").asText()).isEqualTo("RETURNED");
        assertThat(post(path, landlord, Map.of("reason", "again")).status()).isEqualTo(409);
        assertThat(post("/v1/webhooks/" + event + "/manual-match", landlord, Map.of("invoiceId", invoice)).status()).isEqualTo(409);
        assertThat(balance(landlord, building, "1100")).isZero();
        assertThat(balance(landlord, building, "2190")).isZero();
        String tx = jdbc.queryForObject("SELECT external_tx_id FROM bank_webhook_events WHERE id = ?::uuid", String.class, event);
        JsonNode again = transfer(tx, 500_000L, "tien phong").body();
        assertThat(again.get("deduplicated").asBoolean()).isTrue();
        assertThat(again.get("outcome").asText()).isEqualTo("RETURNED");

        for (int round = 0; round < 8; round++) {
            String next = waiting(account, 10_000L);
            assertThat(together(List.of(
                    () -> post("/v1/webhooks/" + next + "/return", landlord, Map.of("reason", "race")),
                    () -> post("/v1/webhooks/" + next + "/manual-match", landlord, Map.of("invoiceId", invoice))))).containsExactlyInAnyOrder(200, 409);
            assertSound(landlord, building);
        }
    }

    @Test
    void creditAfterTheSettlementGoesBackToTheTenantOnce() throws Exception {
        String landlord = login("landlord");
        String building = newBuilding(landlord, unique("ACC"));
        String lease = leaseIn(landlord, building, 5_000_000L);
        String ref = newInvoice(landlord, lease, "2027-01").get("referenceCode").asText();
        assertThat(post("/v1/leases/" + lease + "/settle-deposit", landlord, Map.of("damageFeeVnd", 0)).status()).isEqualTo(200);
        transfer(unique("LATE"), 700_000L, ref);
        long cash = balance(landlord, building, "1100");

        String path = "/v1/leases/" + lease + "/repay-credit";
        assertThat(post(path, login("accountant"), Map.of("amountVnd", 1)).status()).isEqualTo(403);
        assertThat(post(path, landlord, Map.of("amountVnd", 700_001)).status()).isEqualTo(409);
        assertThat(post(path, landlord, Map.of("amountVnd", 200_000)).body().get("lease").get("creditBalanceVnd").asLong()).isEqualTo(500_000L);
        Callable<Reply> rest = () -> post(path, landlord, Map.of("amountVnd", 500_000, "note", "cash"));
        assertThat(together(List.of(rest, rest, rest))).containsExactlyInAnyOrder(200, 409, 409);
        assertThat(balance(landlord, building, "2100")).isZero();
        assertThat(balance(landlord, building, "1100")).isEqualTo(cash - 700_000L);
        assertSound(landlord, building);
    }

    private JsonNode fee(String staff, String invoice, Map<String, Object> body, int status) {
        Reply reply = post("/v1/invoices/" + invoice + "/apply-late-fee", staff, body);
        assertThat(reply.status()).as("%s", reply.body()).isEqualTo(status);
        return reply.body().get("invoice");
    }

    @Test
    void aLateFeeFollowsTheDueDateAndStopsAtItsCap() {
        String staff = login("accountant");
        String landlord = login("landlord");
        String building = newBuilding(landlord, unique("ACC"));
        JsonNode invoice = newInvoice(staff, leaseIn(landlord, building, 0), "2027-01");
        String id = invoice.get("id").asText();
        assertThat(LocalDate.parse(invoice.get("dueDate").asText())).isEqualTo(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(5));
        fee(staff, id, null, 409);
        fee(staff, id, Map.of("customFeeVnd", 10_000), 409);
        overdue(id, 0);
        fee(staff, id, Map.of(), 409);

        overdue(id, 3); // 3% of 3,150,000, to the thousand
        assertThat(get("/v1/invoices/" + id, staff).body().get("invoice").get("lateFeeChargeableVnd").asLong()).isEqualTo(95_000L);
        assertThat(fee(staff, id, null, 200).get("lateFeeVnd").asLong()).isEqualTo(95_000L);
        fee(staff, id, null, 409);
        fee(staff, id, Map.of("daysOverdue", 9), 409); // the caller does not decide how late it is

        overdue(id, 5); // no fee on the fee: 5% of the bill in all
        assertThat(fee(staff, id, null, 200).get("lateFeeVnd").asLong()).isEqualTo(158_000L);
        overdue(id, 400);
        fee(staff, id, Map.of("customFeeVnd", 157_001), 400);
        fee(staff, id, Map.of("customFeeVnd", 57_000), 200);
        assertThat(fee(staff, id, null, 200).get("lateFeeVnd").asLong()).as("10%% in all").isEqualTo(315_000L);
        fee(staff, id, null, 409);
        fee(staff, id, Map.of("customFeeVnd", 1), 409);
        assertSound(staff, building);
    }

    @Test
    void aSmallRestIsNotBuriedUnderAFeeAndDamageCarriesNone() {
        String landlord = login("landlord");
        JsonNode invoice = newInvoice(landlord, newLease(landlord, unique("F"), 0), "2027-01");
        String id = invoice.get("id").asText();
        transfer(unique("MOST"), invoice.get("totalAmountVnd").asLong() - 30_000L, invoice.get("referenceCode").asText());
        overdue(id, 9);
        assertThat(fee(landlord, id, null, 200).get("lateFeeVnd").asLong()).isEqualTo(30_000L);
        transfer(unique("REST"), 30_000L, invoice.get("referenceCode").asText());
        fee(landlord, id, null, 409); // only the fee itself is open now

        String lease = newLease(landlord, unique("F"), 0);
        post("/v1/leases/" + lease + "/settle-deposit", landlord, Map.of("damageFeeVnd", 900_000));
        String damage = jdbc.queryForObject("SELECT id::text FROM invoices WHERE lease_id = ?::uuid", String.class, lease);
        overdue(damage, 9);
        fee(landlord, damage, null, 409);
        fee(landlord, damage, Map.of("customFeeVnd", 1000), 409);
    }

    @Test
    void aNewAccountReachesEveryOpenInvoice() {
        String landlord = login("landlord");
        String building = newBuilding(landlord, "1111000011");
        String lease = leaseIn(landlord, building, 0);
        JsonNode paid = newInvoice(landlord, lease, "2027-01");
        transfer(unique("PAID"), paid.get("totalAmountVnd").asLong(), paid.get("referenceCode").asText());
        JsonNode open = newInvoice(landlord, lease, "2027-02");
        String paidQr = qr(landlord, paid);

        house.put("bankAccountNo", "2222000022");
        house.put("paymentTermDays", 10);
        String path = "/v1/buildings/" + building;
        assertThat(put(path, login("accountant"), house).status()).isEqualTo(403);
        assertThat(put("/v1/buildings/" + UUID.randomUUID(), landlord, house).status()).isEqualTo(404);
        Map<String, Object> bad = new HashMap<>(house);
        bad.put("bankBin", "12");
        assertThat(put(path, landlord, bad).status()).isEqualTo(400);
        bad.put("bankBin", "970436");
        bad.put("paymentTermDays", 61);
        assertThat(put(path, landlord, bad).status()).isEqualTo(400);
        assertThat(qr(landlord, open)).contains("1111000011");

        assertThat(put(path, landlord, house).body().get("building").get("bankAccountNo").asText()).isEqualTo("2222000022");
        assertThat(qr(landlord, open)).contains("2222000022").doesNotContain("1111000011");
        assertThat(VietQrGenerator.verifyCrc(qr(landlord, open))).isTrue();
        assertThat(qr(landlord, paid)).isEqualTo(paidQr);
        assertThat(jdbc.queryForObject("SELECT detail FROM audit_logs WHERE action = 'building.updated' AND resource_id = ?", String.class, house.get("name")))
                .contains("970436 2222000022").contains("before to 970436 1111000011");

        Map<String, Object> stale = new HashMap<>(house);
        stale.put("version", 0);
        stale.put("bankAccountNo", "1111000011");
        assertThat(put(path, landlord, stale).status()).as("a form from before the change").isEqualTo(409);
        assertThat(qr(landlord, open)).contains("2222000022");
        stale.put("version", version(building));
        stale.put("bankAccountNo", "2222000022");
        assertThat(put(path, landlord, stale).body().get("building").get("version").asLong()).isEqualTo(version(building));
        bad.putAll(house);
        bad.put("name", "a\0b");
        assertThat(put(path, landlord, bad).status()).isEqualTo(400);

        house.remove("paymentTermDays"); // an older client leaves the term alone
        assertThat(put(path, landlord, house).body().get("building").get("paymentTermDays").asInt()).isEqualTo(10);
        assertThat(LocalDate.parse(newInvoice(landlord, lease, "2027-03").get("dueDate").asText()))
                .isEqualTo(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(10));
    }

    @Test
    void noInvoiceKeepsTheOldAccountWhateverHappensAtTheSameTime() throws Exception {
        String landlord = login("landlord");
        String building = newBuilding(landlord, "1000000000");
        List<String> leases = new ArrayList<>();
        for (int i = 0; i < 6; i++) leases.add(leaseIn(landlord, building, 0));
        for (int round = 1; round <= 12; round++) {
            String period = "2028-%02d".formatted(round);
            String account = "20000000%02d".formatted(round);
            Map<String, Object> change = new HashMap<>(house);
            change.put("bankAccountNo", account);
            List<Map<String, Object>> entries = leases.subList(0, 3).stream()
                    .map(l -> Map.<String, Object>of("leaseId", l, "newElecMeter", 0, "newWaterMeter", 0)).toList();
            String earlier = jdbc.query("SELECT reference_code FROM invoices WHERE building_id = ?::uuid AND status = 'UNPAID' LIMIT 1",
                    rs -> rs.next() ? rs.getString(1) : "none", building);
            List<Callable<Reply>> calls = new ArrayList<>(List.of(
                    () -> put("/v1/buildings/" + building, landlord, change),
                    () -> post("/v1/buildings/" + building + "/batch-bill", landlord, Map.of("billingPeriod", period, "entries", entries)),
                    () -> transfer(unique("PART"), 5_000L, earlier),
                    () -> newInvoice(landlord, leaseIn(landlord, building, 0), period) != null ? new Reply(200, null) : new Reply(500, null)));
            for (String lease : leases.subList(3, 6)) calls.add(() -> post("/v1/invoices", landlord, invoiceRequest(lease, period)));
            assertThat(together(calls)).allMatch(s -> s == 200 || s == 201);
            assertThat(jdbc.queryForList("SELECT DISTINCT vietqr_payload LIKE '%' || ? || '%' FROM invoices WHERE building_id = ?::uuid AND status <> 'PAID'",
                    Boolean.class, account, building)).as("round %d", round).containsExactly(true);
        }
    }

    /** Runs the call while another transaction holds what `hold` took, and answers what came of it. */
    private Reply waitsFor(Runnable hold, Callable<Reply> call) throws Exception {
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Reply> running = tx.execute(s -> {
                hold.run();
                Future<Reply> started = pool.submit(call);
                assertThatThrownBy(() -> started.get(700, TimeUnit.MILLISECONDS)).as("has to wait").isInstanceOf(TimeoutException.class);
                return started;
            });
            return running.get(20, TimeUnit.SECONDS);
        }
    }

    @Test
    void billingAndANewAccountWaitForEachOther() throws Exception {
        String landlord = login("landlord");
        String building = newBuilding(landlord, "3333000033");
        String lease = leaseIn(landlord, building, 0);

        Reply billed = waitsFor(() -> jdbc.update("UPDATE buildings SET bank_account_no = '4444000044' WHERE id = ?::uuid", building),
                () -> post("/v1/invoices", landlord, invoiceRequest(lease, "2027-01")));
        JsonNode invoice = billed.body().get("invoice");
        assertThat(invoice.get("vietqrPayload").asText()).contains("4444000044");

        house.put("bankAccountNo", "5555000055");
        Reply changed = waitsFor(() -> jdbc.queryForList("SELECT 1 FROM unit_leases WHERE id = ?::uuid FOR UPDATE", lease),
                () -> put("/v1/buildings/" + building, landlord, house));
        assertThat(changed.status()).isEqualTo(200);
        assertThat(qr(landlord, invoice)).contains("5555000055");
    }

    @Test
    void twoPeopleUndoAMatchOnce() throws Exception {
        String landlord = login("landlord");
        String building = newBuilding(landlord, unique("ACC"));
        JsonNode bill = newInvoice(landlord, leaseIn(landlord, building, 0), "2027-01");
        String paid = unique("TWICE");
        transfer(paid, 20_000L, bill.get("referenceCode").asText());
        transfer(unique("OTHER"), 20_000L, bill.get("referenceCode").asText());
        String event = jdbc.queryForObject("SELECT id::text FROM bank_webhook_events WHERE external_tx_id = ?", String.class, paid);
        Reply second = waitsFor(() -> jdbc.update("UPDATE bank_webhook_events SET outcome = 'UNMATCHED', matched_invoice_id = NULL WHERE id = ?::uuid", event),
                () -> undo(landlord, event));
        assertThat(second.status()).isEqualTo(409);
        assertThat(invoice(landlord, bill.get("id").asText()).get("paidAmountVnd").asLong()).isEqualTo(40_000L);
    }

    private Map<String, Object> terms(String landlord, String building, String lease) {
        for (JsonNode l : get("/v1/buildings/" + building + "/overview", landlord).body().get("leases")) {
            if (!l.get("id").asText().equals(lease)) continue;
            Map<String, Object> body = new HashMap<>();
            for (String key : List.of("tenantName", "tenantPhone", "occupants", "monthlyRentVnd", "securityDepositVnd", "lastElecMeter", "lastWaterMeter", "version")) {
                body.put(key, l.get(key));
            }
            return body;
        }
        throw new AssertionError(lease);
    }

    @Test
    void aLeaseChangesFromTheNextInvoiceOnAndTheLedgerFollowsTheDeposit() {
        String landlord = login("landlord");
        String building = newBuilding(landlord, unique("ACC"));
        String lease = leaseIn(landlord, building, 5_000_000);
        String path = "/v1/leases/" + lease;
        JsonNode before = newInvoice(landlord, lease, "2027-01");

        Map<String, Object> terms = terms(landlord, building, lease);
        assertThat(put(path, login("accountant"), terms).status()).isEqualTo(403);
        terms.putAll(Map.of("tenantName", " Lan ", "occupants", 2, "monthlyRentVnd", 4_000_000));
        Reply changed = put(path, landlord, terms);
        assertThat(changed.status()).as("%s", changed.body()).isEqualTo(200);
        assertThat(changed.body().get("lease").get("tenantName").asText()).isEqualTo("Lan");
        assertThat(put(path, landlord, terms).status()).as("the form is old now").isEqualTo(409);
        assertThat(invoice(landlord, before.get("id").asText()).get("totalAmountVnd")).isEqualTo(before.get("totalAmountVnd"));
        JsonNode after = newInvoice(landlord, lease, "2027-02");
        assertThat(after.get("rentAmountVnd").asLong()).isEqualTo(4_000_000L);
        assertThat(after.get("serviceFeeVnd").asLong()).isEqualTo(300_000L);

        long cash = balance(landlord, building, "1100");
        for (long deposit : new long[]{6_500_000L, 1_000_000L, 0L}) {
            terms = terms(landlord, building, lease);
            terms.put("securityDepositVnd", deposit);
            assertThat(put(path, landlord, terms).status()).as("needs a reason").isEqualTo(400);
            terms.put("reason", "agreed");
            assertThat(put(path, landlord, terms).status()).isEqualTo(200);
            assertThat(balance(landlord, building, "1100")).isEqualTo(cash + deposit - 5_000_000L);
            assertSound(landlord, building);
        }

        // A new meter starts at zero
        assertThat(newInvoiceWith(landlord, lease, "2027-03", 120).status()).isEqualTo(201);
        assertThat(newInvoiceWith(landlord, lease, "2027-04", 30).status()).isEqualTo(400);
        terms = terms(landlord, building, lease);
        terms.put("lastElecMeter", 0);
        assertThat(put(path, landlord, terms).status()).isEqualTo(400);
        terms.put("reason", "new meter");
        assertThat(put(path, landlord, terms).status()).isEqualTo(200);
        assertThat(newInvoiceWith(landlord, lease, "2027-04", 30).body().get("invoice").get("elecKwh").asInt()).isEqualTo(30);
        assertThat(jdbc.queryForObject("SELECT detail FROM audit_logs WHERE action = 'lease.updated' ORDER BY created_at DESC LIMIT 1", String.class))
                .contains("meters=120/0", "meters=0/0", "new meter");

        terms = terms(landlord, building, lease);
        for (String key : terms.keySet().stream().filter(k -> !k.equals("tenantPhone")).toList()) {
            Map<String, Object> incomplete = new HashMap<>(terms);
            incomplete.remove(key);
            assertThat(put(path, landlord, incomplete).status()).as("without " + key).isEqualTo(400);
        }
        assertThat(post(path + "/settle-deposit", landlord, Map.of("damageFeeVnd", 0)).status()).isEqualTo(200);
        assertThat(put(path, landlord, terms(landlord, building, lease)).status()).as("settled").isEqualTo(409);
        assertSound(landlord, building);
    }

    /** Otherwise the new bill would start from a reading that nobody meant, and the use of a month would be lost. */
    @Test
    void aBillIsNotVoidedAfterItsMetersWereChanged() {
        String landlord = login("landlord");
        String building = newBuilding(landlord, unique("ACC"));
        String lease = leaseIn(landlord, building, 0);
        String path = "/v1/leases/" + lease;
        String older = newInvoiceWith(landlord, lease, "2027-01", 50).body().get("invoice").get("id").asText();
        String wrong = newInvoiceWith(landlord, lease, "2027-02", 1200).body().get("invoice").get("id").asText();
        Map<String, Object> terms = terms(landlord, building, lease);
        terms.putAll(Map.of("lastElecMeter", 120, "reason", "typing error"));
        assertThat(put(path, landlord, terms).status()).isEqualTo(200);
        Reply refused = post("/v1/invoices/" + wrong + "/void", landlord, Map.of());
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body().get("error").asText()).contains("1200 kWh and 0 m³");

        terms = terms(landlord, building, lease);
        terms.putAll(Map.of("lastElecMeter", 1200, "reason", "back"));
        assertThat(put(path, landlord, terms).status()).isEqualTo(200);
        assertThat(post("/v1/invoices/" + wrong + "/void", landlord, Map.of()).status()).isEqualTo(200);
        assertThat(newInvoiceWith(landlord, lease, "2027-02", 120).body().get("invoice").get("elecKwh").asInt()).isEqualTo(70);
        assertThat(post("/v1/invoices/" + older + "/void", landlord, Map.of()).status()).as("not the last bill").isEqualTo(200);
        assertThat(terms(landlord, building, lease).get("lastElecMeter")).hasToString("120");
        assertSound(landlord, building);
    }

    private Reply newInvoiceWith(String staff, String lease, String period, int kwh) {
        Map<String, Object> body = invoiceRequest(lease, period);
        body.put("newElecMeter", kwh);
        return post("/v1/invoices", staff, body);
    }

    /** The settlement pays out the deposit that it finds after the lock. */
    @Test
    void aChangedDepositAndASettlementWaitForEachOther() throws Exception {
        String landlord = login("landlord");
        String building = newBuilding(landlord, unique("ACC"));
        String lease = leaseIn(landlord, building, 5_000_000);
        Map<String, Object> terms = terms(landlord, building, lease);
        terms.putAll(Map.of("securityDepositVnd", 1_000_000, "reason", "typing error"));
        Reply late = waitsFor(() -> jdbc.update("UPDATE unit_leases SET version = version + 1 WHERE id = ?::uuid", lease), () -> put("/v1/leases/" + lease, landlord, terms));
        assertThat(late.status()).isEqualTo(409);
        assertThat(together(List.of(
                () -> put("/v1/leases/" + lease, landlord, terms(landlord, building, lease)),
                () -> post("/v1/leases/" + lease + "/settle-deposit", landlord, Map.of("damageFeeVnd", 0))))).last().isEqualTo(200);
        assertSound(landlord, building);
        assertThat(balance(landlord, building, "2200")).isZero();
    }

    private long version(String building) {
        return jdbc.queryForObject("SELECT version FROM buildings WHERE id = ?::uuid", Long.class, building);
    }

    private Reply put(String path, String token, Object body) {
        return call(HttpMethod.PUT, path, token, body);
    }

    private String qr(String staff, JsonNode invoice) {
        return get("/v1/invoices/" + invoice.get("id").asText(), staff).body().get("invoice").get("vietqrPayload").asText();
    }
}
