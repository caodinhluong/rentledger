package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

/** What is left of a transfer pays what the same tenant still owes, and an undo takes all of it back. */
class SurplusIT extends ApiTestSupport {

    private static final long DUE = RENT + 150_000;

    record Bill(String id, String reference) {}

    private String landlord;
    private String lease;

    @BeforeEach
    void tenant() {
        landlord = login("landlord");
        lease = newLease(landlord, unique("S"), 0);
    }

    private Bill bill(String lease, String period) {
        JsonNode invoice = newInvoice(landlord, lease, period);
        return new Bill(invoice.get("id").asText(), invoice.get("referenceCode").asText());
    }

    private JsonNode pay(long amount, String memo) {
        Reply reply = transfer(unique("SUR"), amount, memo);
        assertThat(reply.status()).isEqualTo(200);
        return reply.body();
    }

    private JsonNode invoice(Bill bill) {
        return get("/v1/invoices/" + bill.id, landlord).body().get("invoice");
    }

    private void assertPaid(Bill bill, long paid, long ofThatCredit, String status) {
        JsonNode invoice = invoice(bill);
        assertThat(List.of(invoice.get("paidAmountVnd").asLong(), invoice.get("creditAppliedVnd").asLong())).as(bill.reference).containsExactly(paid, ofThatCredit);
        assertThat(invoice.get("status").asText()).isEqualTo(status);
    }

    private void assertCredit(String lease, long credit) {
        assertThat(jdbc.queryForObject("SELECT credit_balance_vnd FROM unit_leases WHERE id = ?::uuid", Long.class, lease)).isEqualTo(credit);
        assertThat(integrity(landlord).get("ok").asBoolean()).isTrue();
    }

    private String transferOn(Bill bill) {
        return get("/v1/invoices/" + bill.id + "/transfers", landlord).body().get("events").get(0).get("id").asText();
    }

    private Reply undo(String transfer) {
        return post("/v1/webhooks/" + transfer + "/undo-match", landlord, Map.of("reason", "other tenant"));
    }

    @Test
    void theCodeOfLastMonthPaysThisMonth() {
        Bill january = bill(lease, "2027-01");
        assertThat(pay(DUE, january.reference).get("surplusPaidVnd").asLong()).isZero();
        Bill february = bill(lease, "2027-02");
        String tx = unique("SUR");
        for (boolean again : List.of(false, true)) {
            JsonNode result = transfer(tx, DUE, january.reference).body();
            assertThat(result.get("deduplicated").asBoolean()).isEqualTo(again);
            assertThat(result.get("surplusPaidVnd").asLong()).isEqualTo(DUE);
        }
        assertPaid(january, DUE, 0, "PAID");
        assertPaid(february, DUE, DUE, "PAID");
        assertCredit(lease, 0);
        for (Bill side : List.of(january, february)) {
            JsonNode surplus = get("/v1/invoices/" + side.id + "/transfers", login("accountant")).body().get("surplus");
            assertThat(surplus).hasSize(1);
            assertThat(surplus.get(0).get("matchedReference").asText()).isEqualTo(january.reference);
            assertThat(surplus.get(0).get("paidReference").asText()).isEqualTo(february.reference);
            assertThat(surplus.get(0).get("amountVnd").asLong()).isEqualTo(DUE);
        }
    }

    @Test
    void paysTheOldestFirstAndKeepsTheRestAsCredit() {
        Bill march = bill(lease, "2027-03");
        Bill february = bill(lease, "2027-02");
        Bill january = bill(lease, "2027-01");
        assertThat(pay(DUE + DUE + 1_000, march.reference).get("surplusPaidVnd").asLong()).isEqualTo(DUE + 1_000);
        assertPaid(march, DUE, 0, "PAID");
        assertPaid(january, DUE, DUE, "PAID");
        assertPaid(february, 1_000, 1_000, "PARTIALLY_PAID");
        assertThat(invoice(february).get("vietqrPayload").asText()).as("asks for the rest").contains("5407" + (DUE - 1_000));
        assertThat(pay(DUE, february.reference).get("overpaymentCreditedVnd").asLong()).isEqualTo(1_000);
        assertCredit(lease, 1_000);
    }

    @Test
    void doesNotTouchOtherTenantsOrCreditFromBefore() {
        Bill january = bill(lease, "2027-01");
        pay(DUE + 500_000, january.reference);
        Map<String, Object> request = invoiceRequest(lease, "2027-02");
        request.put("autoApplyCredit", false);
        JsonNode february = post("/v1/invoices", landlord, request).body().get("invoice");
        Bill neighbour = bill(newLease(landlord, unique("S"), 0), "2027-01");
        pay(1_000, january.reference);
        assertPaid(new Bill(february.get("id").asText(), ""), 1_000, 1_000, "PARTIALLY_PAID");
        assertPaid(neighbour, 0, 0, "UNPAID");
        assertCredit(lease, 500_000);
    }

    @Test
    void anUndoTakesEverythingBackAndTheTransferCanPaySomebodyElse() {
        Bill january = bill(lease, "2027-01");
        Bill february = bill(lease, "2027-02");
        String qr = invoice(february).get("vietqrPayload").asText();
        pay(DUE + DUE + 1_000, january.reference);
        String transfer = transferOn(january);
        assertThat(undo(transfer).status()).isEqualTo(200);
        assertPaid(january, 0, 0, "UNPAID");
        assertPaid(february, 0, 0, "UNPAID");
        assertThat(invoice(february).get("vietqrPayload").asText()).isEqualTo(qr);
        assertCredit(lease, 0);
        assertThat(get("/v1/invoices/" + february.id + "/transfers", landlord).body().get("surplus")).isEmpty();

        String neighbour = newLease(landlord, unique("S"), 0);
        Bill first = bill(neighbour, "2027-01");
        Bill second = bill(neighbour, "2027-02");
        JsonNode matched = post("/v1/webhooks/" + transfer + "/manual-match", landlord, Map.of("invoiceId", second.id)).body();
        assertThat(matched.get("surplusPaidVnd").asLong()).isEqualTo(DUE);
        assertPaid(first, DUE, DUE, "PAID");
        assertCredit(neighbour, 1_000);
        assertThat(undo(transfer).status()).as("a second time").isEqualTo(200);
        assertPaid(first, 0, 0, "UNPAID");
        assertCredit(neighbour, 0);
    }

    @Test
    void anUndoThatIsRefusedChangesNothing() {
        Bill january = bill(lease, "2027-01");
        Bill february = bill(lease, "2027-02");
        pay(DUE + DUE + 1_000, january.reference);
        String transfer = transferOn(january);
        assertThat(post("/v1/leases/" + lease + "/repay-credit", landlord, Map.of("amountVnd", 1_000)).status()).isEqualTo(200);
        Reply refused = undo(transfer);
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body().toString()).contains("1000 VND of this transfer", "and 0 VND of credit is left");
        assertPaid(january, DUE, 0, "PAID");
        assertPaid(february, DUE, DUE, "PAID");
        assertCredit(lease, 0);
        assertThat(get("/v1/invoices/" + february.id + "/transfers", landlord).body().get("surplus")).hasSize(1);
    }

    /** Otherwise nobody could void a wrong bill that was paid by itself, once the rest of the credit is gone. */
    @Test
    void creditCanBeTakenBackFromAWrongInvoice() {
        Bill january = bill(lease, "2027-01");
        Bill february = bill(lease, "2027-02");
        pay(DUE + DUE + 1_000, january.reference);
        String transfer = transferOn(january);
        assertThat(post("/v1/leases/" + lease + "/repay-credit", landlord, Map.of("amountVnd", 1_000)).status()).isEqualTo(200);
        String release = "/v1/invoices/" + february.id + "/release-credit";
        assertThat(post(release, login("accountant"), null).status()).isEqualTo(403);
        assertThat(post(release, landlord, null).status()).isEqualTo(200);
        assertThat(post(release, landlord, null).status()).as("nothing left").isEqualTo(409);
        assertPaid(february, 0, 0, "UNPAID");
        assertCredit(lease, DUE);
        assertThat(get("/v1/invoices/" + january.id + "/transfers", landlord).body().get("surplus")).isEmpty();
        assertThat(post("/v1/invoices/" + february.id + "/void", landlord, Map.of("reason", "wrong meter")).status()).isEqualTo(200);
        assertThat(undo(transfer).status()).as("1,000 was paid back").isEqualTo(409);
        assertCredit(lease, DUE);
    }

    @Test
    void releasesOnlyCreditAndNotMoney() {
        Bill january = bill(lease, "2027-01");
        pay(DUE + 1_000, january.reference);
        Bill february = bill(lease, "2027-02");
        pay(5_000, february.reference);
        assertPaid(february, 6_000, 1_000, "PARTIALLY_PAID");
        assertThat(post("/v1/invoices/" + february.id + "/release-credit", landlord, null).status()).isEqualTo(200);
        assertPaid(february, 5_000, 0, "PARTIALLY_PAID");
        assertCredit(lease, 1_000);
        assertThat(undo(transferOn(january)).status()).isEqualTo(200);
        assertCredit(lease, 0);
    }

    @Test
    void paysWhatTheTextNamesBeforeOlderInvoices() {
        Bill january = bill(lease, "2027-01");
        Bill february = bill(lease, "2027-02");
        Bill march = bill(lease, "2027-03");
        pay(DUE + DUE, february.reference + " " + march.reference);
        assertPaid(february, DUE, 0, "PAID");
        assertPaid(march, DUE, DUE, "PAID");
        assertPaid(january, 0, 0, "UNPAID");
    }

    /** Somebody paid for two rooms: which one gets the rest is not for us to guess. */
    @Test
    void theRestWaitsAsCreditIfTheTextNamesAnotherTenant() {
        Bill january = bill(lease, "2027-01");
        Bill february = bill(lease, "2027-02");
        Bill neighbour = bill(newLease(landlord, unique("S"), 0), "2027-01");
        assertThat(pay(DUE + DUE, january.reference + " " + neighbour.reference).get("surplusPaidVnd").asLong()).isZero();
        assertPaid(february, 0, 0, "UNPAID");
        assertCredit(lease, DUE);
        pay(DUE, neighbour.reference);
        assertThat(pay(1_000, january.reference + " " + neighbour.reference).get("surplusPaidVnd").asLong()).as("the other one is paid").isEqualTo(1_000);
    }

    @Test
    void anUndoLeavesWhatOthersPaid() {
        Bill january = bill(lease, "2027-01");
        Bill february = bill(lease, "2027-02");
        pay(DUE + 1_000, january.reference);
        String transfer = transferOn(january);
        pay(DUE - 1_000, february.reference);
        assertPaid(february, DUE, 1_000, "PAID");
        assertThat(undo(transfer).status()).isEqualTo(200);
        assertPaid(february, DUE - 1_000, 0, "PARTIALLY_PAID");
        assertCredit(lease, 0);
    }

    @Test
    void paysTheDebtOfALeaseThatIsSettled() {
        Bill january = bill(lease, "2027-01");
        Bill february = bill(lease, "2027-02");
        assertThat(post("/v1/leases/" + lease + "/settle-deposit", landlord, Map.of("damageFeeVnd", 0)).status()).isEqualTo(200);
        assertThat(pay(DUE + DUE, february.reference).get("surplusPaidVnd").asLong()).isEqualTo(DUE);
        assertPaid(january, DUE, DUE, "PAID");
        assertCredit(lease, 0);
    }

    @Test
    void manyAtOnceDoNotLoseADong() throws Exception {
        for (int i = 0; i < 4; i++) {
            String busy = newLease(landlord, unique("S"), 0);
            Bill january = bill(busy, "2027-01");
            Bill february = bill(busy, "2027-02");
            pay(DUE, january.reference);
            String first = transferOn(january);
            List<Callable<Reply>> calls = new ArrayList<>(List.of(() -> undo(first), () -> undo(first),
                    () -> post("/v1/invoices", landlord, invoiceRequest(busy, "2027-03")),
                    () -> post("/v1/invoices/" + february.id + "/apply-credit", landlord, null),
                    () -> post("/v1/invoices/" + february.id + "/release-credit", landlord, null)));
            for (int n = 0; n < 4; n++) calls.add(() -> transfer(unique("SUR"), DUE, january.reference));
            List<Integer> statuses = together(calls);
            assertThat(statuses).allMatch(status -> status == 200 || status == 201 || status == 409);
            assertThat(statuses.subList(statuses.size() - 4, statuses.size())).as("no transfer is lost").containsOnly(200);
            // Whatever the order was: what came in and was not undone is on the invoices or credit
            long kept = jdbc.queryForObject("SELECT sum(e.amount_vnd) FROM bank_webhook_events e JOIN invoices i ON i.id = e.matched_invoice_id WHERE i.lease_id = ?::uuid", Long.class, busy);
            long there = jdbc.queryForObject("SELECT credit_balance_vnd + (SELECT sum(paid_amount_vnd) FROM invoices WHERE lease_id = l.id) FROM unit_leases l WHERE id = ?::uuid", Long.class, busy);
            assertThat(there).isEqualTo(kept);
            assertThat(integrity(landlord).get("ok").asBoolean()).isTrue();
        }
    }
}
