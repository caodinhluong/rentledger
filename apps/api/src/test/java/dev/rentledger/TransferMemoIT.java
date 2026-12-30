package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rentledger.security.AuthService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** What the text of a transfer pays, and what it only suggests. Two new landlords per test. */
class TransferMemoIT extends ApiTestSupport {

    private static final String PASSWORD = "a password for this test";
    private static final long DUE = RENT + 150_000;

    record House(String landlord, String building, String accountNo) {}
    record Bill(String id, String reference) {}

    @Autowired AuthService auth;
    private House mine;
    private House other;

    @BeforeEach
    void twoLandlords() {
        mine = newHouse(newLandlord());
        other = newHouse(newLandlord());
    }

    /** The other tests expect that there is one landlord. */
    @AfterEach
    void leave() {
        jdbc.update("UPDATE app_users SET closed_at = now() WHERE email LIKE '%@memo.test'");
    }

    private String newLandlord() {
        String email = unique("l").toLowerCase() + "@memo.test";
        assertThat(auth.createLandlord(email, PASSWORD)).isTrue();
        return signIn(email, PASSWORD).body().get("accessToken").asText();
    }

    private House newHouse(String landlord) {
        String account = unique("ACC");
        String building = post("/v1/buildings", landlord, Map.of("name", "House " + account, "address", "1 Street", "bankBin", "970436",
                "bankName", "VCB", "bankAccountNo", account, "bankAccountName", "OWNER", "waterPriceVnd", 20_000, "serviceFeePerPersonVnd", 150_000))
                .body().get("building").get("id").asText();
        return new House(landlord, building, account);
    }

    private String lease(House house, String unit, String tenant, String phone) {
        Map<String, Object> request = new HashMap<>(leaseRequest(house.building, unit, 0));
        request.put("tenantName", tenant);
        request.put("tenantPhone", phone);
        return post("/v1/leases", house.landlord, request).body().get("lease").get("id").asText();
    }

    private Bill bill(House house, String lease, String period) {
        JsonNode invoice = newInvoice(house.landlord, lease, period);
        return new Bill(invoice.get("id").asText(), invoice.get("referenceCode").asText());
    }

    private Bill bill(House house, String unit) {
        return bill(house, lease(house, unit, "Tenant of " + unit, ""), "2027-01");
    }

    private Reply transferTo(long amount, String memo) {
        return transferTo(mine, amount, memo);
    }

    private Reply transferTo(House house, long amount, String memo) {
        return signed(mapper.createObjectNode().put("externalTxId", unique("MEMO")).put("bankCode", "VCB").put("amountVnd", amount)
                .put("memo", memo).put("accountNo", house.accountNo).toString());
    }

    private JsonNode pay(House house, long amount, String memo) {
        Reply reply = transferTo(house, amount, memo);
        assertThat(reply.status()).isEqualTo(200);
        return reply.body();
    }

    private List<String> suggested(House house, long amount, String memo) {
        String tx = pay(house, amount, memo).get("externalTxId").asText();
        JsonNode queue = get("/v1/webhooks/unmatched", house.landlord).body();
        for (JsonNode event : queue.get("events")) {
            if (!event.get("externalTxId").asText().equals(tx)) continue;
            JsonNode found = queue.get("suggestions").get(event.get("id").asText());
            assertThat(get("/v1/buildings/" + house.building + "/overview", house.landlord).body().get("matchSuggestions")).isEqualTo(queue.get("suggestions"));
            return found == null ? List.of() : found.findValuesAsText("invoiceId");
        }
        throw new AssertionError(tx + " is not in the queue");
    }

    private void assertLedgerAgrees(House house) {
        assertThat(integrity(house.landlord, house.building).get("ok").asBoolean()).isTrue();
    }

    @Test
    void aCodeThatTheBankChangedStillPays() {
        Bill bill = bill(mine, "P302");
        String code = bill.reference;
        String spaced = code.substring(0, 2) + " " + code.substring(2, 8) + " " + code.substring(8, 12) + " " + code.substring(12);
        for (String memo : List.of(code + "chuyen tien", "MBVCB.123." + spaced + ".CT tu 0123", "QR" + code.toLowerCase() + "FT26356")) {
            JsonNode result = pay(mine, 1_000, memo);
            assertThat(result.get("invoiceId").asText()).as(memo).isEqualTo(bill.id);
            assertThat(result.get("extractedRefCode").asText()).as(memo).isEqualTo(code);
        }
        assertLedgerAgrees(mine);
    }

    @Test
    void ofSeveralCodesTheOneThatStillAsksForMoneyCounts() {
        String lease = lease(mine, "P302", "Nguyen Van An", "");
        Bill january = bill(mine, lease, "2027-01");
        Bill february = bill(mine, lease, "2027-02");
        assertThat(pay(mine, DUE, january.reference).get("invoiceStatus").asText()).isEqualTo("PAID");
        assertThat(pay(mine, 1_000, january.reference + " " + february.reference).get("invoiceId").asText()).isEqualTo(february.id);
        Bill first = bill(mine, "P1");
        assertThat(pay(mine, 1_000, first.reference + " " + february.reference).get("invoiceId").asText()).isEqualTo(first.id);
        // Nothing else is named: the money is credit of the tenant, as before
        assertThat(pay(mine, 1_000, january.reference).get("overpaymentCreditedVnd").asLong()).isEqualTo(1_000);
        assertLedgerAgrees(mine);
    }

    @Test
    void aCodeOfAnotherLandlordDoesNotHideTheOwnOne() {
        Bill theirs = bill(other, "P302");
        Bill own = bill(mine, "P302");
        assertThat(pay(mine, 1_000, theirs.reference + " " + own.reference).get("invoiceId").asText()).isEqualTo(own.id);
        assertThat(pay(mine, 1_000, theirs.reference).get("outcome").asText()).isEqualTo("UNMATCHED");
        assertThat(get("/v1/invoices/" + theirs.id, other.landlord).body().get("invoice").get("paidAmountVnd").asLong()).isZero();
    }

    /** Unit P3 with 02A4 at random, and unit P302. */
    @Test
    void aCodeThatIsTheBeginningOfAnotherIsNotMeant() {
        Bill shorter = bill(mine, "P3");
        Bill longer = bill(mine, "P302");
        String code = "RL209901" + unique("P302");
        jdbc.update("UPDATE invoices SET reference_code = ? WHERE id = ?::uuid", code, longer.id);
        jdbc.update("UPDATE invoices SET reference_code = ? WHERE id = ?::uuid", code.substring(0, code.length() - 2), shorter.id);
        pay(mine, DUE, code);
        JsonNode again = pay(mine, 1_000, code);
        assertThat(again.get("invoiceId").asText()).isEqualTo(longer.id);
        assertThat(pay(mine, 1_000, code.substring(0, code.length() - 2)).get("invoiceId").asText()).isEqualTo(shorter.id);
    }

    @Test
    void suggestsWhoMayHavePaid() {
        House second = newHouse(mine.landlord);
        Bill an = bill(mine, lease(mine, "P301", "Nguyễn Văn Ân", "0988 000 301"), "2027-01");
        Bill binh = bill(second, lease(second, "P302", "Trần Bình", "0988 000 302"), "2027-01");
        bill(other, lease(other, "P301", "Nguyễn Văn Ân", "0988 000 301"), "2027-01");

        assertThat(suggested(mine, 5_000, "NGUYEN VAN AN chuyen tien")).containsExactly(an.id);
        assertThat(suggested(mine, 5_000, "tien phong 302 thang 1")).containsExactly(binh.id);
        assertThat(suggested(mine, 5_000, "84988000302")).containsExactly(binh.id);
        assertThat(suggested(mine, 5_000, "NGUYEN VAN AN " + binh.reference.substring(0, binh.reference.length() - 2))).as("the code is the strongest sign").containsExactly(binh.id);
        assertThat(suggested(mine, DUE, "chuyen tien")).containsExactly(an.id, binh.id);
        assertThat(suggested(mine, DUE, "NGUYEN VAN AN")).containsExactly(an.id);
        assertThat(suggested(mine, 5_000, "chuyen tien")).isEmpty();

        pay(mine, DUE, an.reference);
        assertThat(suggested(mine, 5_000, "NGUYEN VAN AN chuyen tien")).as("nothing is open").isEmpty();
        assertThat(suggested(other, 5_000, "NGUYEN VAN AN chuyen tien")).as("only their own").hasSize(1).doesNotContain(an.id);
    }

    /** Unit P3 with 02 at random looks like the beginning of unit P302. */
    @Test
    void aCodeOfAPaidInvoiceDoesNotPointToSomebodyElse() {
        String lease = lease(mine, "P302", "Nguyễn Văn Ân", "");
        Bill paid = bill(mine, lease, "2027-01");
        Bill next = bill(mine, lease, "2027-02");
        Bill wrong = bill(mine, lease(mine, "P3", "Lê Thị Hoa", ""), "2027-01");
        jdbc.update("UPDATE invoices SET reference_code = ? WHERE id = ?::uuid", "RL202701P3" + unique("").substring(0, 4), wrong.id);
        pay(mine, DUE, paid.reference);
        String mistyped = paid.reference.substring(0, paid.reference.length() - 2) + "ZZ";
        assertThat(suggested(mine, 5_000, mistyped + " NGUYEN VAN AN phong 302")).containsExactly(next.id);
        assertThat(suggested(mine, 5_000, mistyped)).isEmpty();
    }

    @Test
    void aVoidedInvoiceIsNotChosen() {
        Bill voided = bill(mine, "P1");
        Bill open = bill(mine, "P2");
        assertThat(post("/v1/invoices/" + voided.id + "/void", mine.landlord, Map.of("reason", "wrong meter")).status()).isEqualTo(200);
        assertThat(pay(mine, 1_000, voided.reference + " " + open.reference).get("invoiceId").asText()).isEqualTo(open.id);
        assertThat(pay(mine, 1_000, voided.reference).get("outcome").asText()).isEqualTo("UNMATCHED");
    }

    /** Otherwise a landlord could send texts to their own account and find out the codes of others. */
    @Test
    void theAnswerDoesNotTellThatACodeOfAnotherLandlordExists() {
        Bill theirs = bill(other, "P302");
        JsonNode result = pay(mine, 1_000, theirs.reference + "QQQ");
        assertThat(result.get("outcome").asText()).isEqualTo("UNMATCHED");
        assertThat(result.toString()).doesNotContain("\"" + theirs.reference + "\"");
        assertThat(get("/v1/webhooks/unmatched", mine.landlord).body().toString()).doesNotContain("\"" + theirs.reference + "\"");
    }

    /** The first one to be paid must not get the money of both. */
    @Test
    void twoTransfersAtOnceWithTheSameTwoCodesPayBoth() throws Exception {
        for (int i = 0; i < 8; i++) {
            Bill first = bill(mine, "A" + i);
            Bill second = bill(mine, "B" + i);
            // The small one names them the other way round, so that a wrong lock order would show
            assertThat(together(List.of(() -> transferTo(DUE, first.reference + " " + second.reference), () -> transferTo(DUE, first.reference + " " + second.reference),
                    () -> transferTo(1_000, second.reference + " " + first.reference)))).containsOnly(200);
            for (Bill bill : List.of(first, second)) {
                assertThat(get("/v1/invoices/" + bill.id, mine.landlord).body().get("invoice").get("status").asText()).isEqualTo("PAID");
            }
        }
        assertLedgerAgrees(mine);
    }

    @Test
    void afterAnUndoTheCodeIsStillThere() {
        Bill bill = bill(mine, "P302");
        pay(mine, 1_000, bill.reference + "chuyen tien");
        String event = get("/v1/invoices/" + bill.id + "/transfers", mine.landlord).body().get("events").get(0).get("id").asText();
        Reply undone = post("/v1/webhooks/" + event + "/undo-match", mine.landlord, Map.of("reason", "another room"));
        assertThat(undone.status()).isEqualTo(200);
        assertThat(undone.body().toString()).contains("\"" + bill.reference + "\"");
        assertLedgerAgrees(mine);
    }

    @Test
    void aSignThatFitsTooManyIsNoSuggestion() {
        for (int i = 1; i <= 4; i++) bill(mine, "P10" + i);
        assertThat(suggested(mine, DUE, "chuyen tien")).isEmpty();
        assertThat(suggested(mine, DUE, "phong 103")).hasSize(1);
    }
}
