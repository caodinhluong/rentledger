package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LedgerIT extends ApiTestSupport {

    @Autowired TransactionTemplate tx;

    private List<Integer> together(List<Callable<Reply>> calls) throws Exception {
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

    @Test
    void paymentsDuringASettlementAreNeitherLostNorRefused() throws Exception {
        String landlord = login("landlord");
        long received = 0;
        for (int round = 0; round < 25; round++) {
            String lease = newLease(landlord, unique("R"), 2_000_000L);
            JsonNode invoice = newInvoice(landlord, lease, "2027-01");
            String ref = invoice.get("referenceCode").asText();
            String id = invoice.get("id").asText();
            List<Callable<Reply>> calls = new ArrayList<>();
            for (int i = 0; i < 5; i++) calls.add(() -> transfer(unique("RACE"), 700_000L, "CK " + ref));
            calls.add(() -> post("/v1/leases/" + lease + "/settle-deposit", landlord, Map.of("damageFeeVnd", 100_000)));
            calls.add(() -> post("/v1/invoices/" + id + "/apply-late-fee", landlord, Map.of("customFeeVnd", 50_000)));
            calls.add(() -> post("/v1/invoices/" + id + "/void", landlord, Map.of("reason", "race")));
            List<Integer> statuses = together(calls);
            assertThat(statuses.subList(0, 6)).as("transfers and settlement").containsOnly(200);
            assertThat(statuses.subList(6, 8)).as("fee and void").allMatch(s -> s == 200 || s == 409);
            assertThat(integrity(landlord).get("ok").asBoolean()).as("round %d: %s", round, integrity(landlord)).isTrue();
            received += 5 * 700_000L;
        }
        assertThat(jdbc.queryForObject("SELECT sum(amount_vnd) FROM bank_webhook_events WHERE external_tx_id LIKE 'RACE%' AND received_at > now() - interval '5 minutes'", Long.class))
                .isGreaterThanOrEqualTo(received);
    }

    @Test
    void creditAndSettlementAtOnceUseTheMoneyOnce() throws Exception {
        String landlord = login("landlord");
        for (int round = 0; round < 10; round++) {
            String lease = newLease(landlord, unique("C"), 0);
            JsonNode first = newInvoice(landlord, lease, "2027-01");
            transfer(unique("OVER"), first.get("totalAmountVnd").asLong() + 1_000_000L, first.get("referenceCode").asText());
            Map<String, Object> next = invoiceRequest(lease, "2027-02");
            next.put("autoApplyCredit", false);
            String second = post("/v1/invoices", landlord, next).body().get("invoice").get("id").asText();
            List<Integer> statuses = together(List.of(
                    () -> post("/v1/invoices/" + second + "/apply-credit", landlord, null),
                    () -> post("/v1/leases/" + lease + "/settle-deposit", landlord, Map.of("damageFeeVnd", 0))));
            assertThat(statuses.get(0)).isIn(200, 409);
            assertThat(statuses.get(1)).isEqualTo(200);
            assertThat(get("/v1/invoices/" + second, landlord).body().get("invoice").get("paidAmountVnd").asLong()).isEqualTo(1_000_000L);
            assertThat(integrity(landlord).get("ok").asBoolean()).isTrue();
        }
    }

    @Test
    void damageBeyondTheDepositBecomesAnInvoiceThatCanBePaid() {
        String landlord = login("landlord");
        String lease = newLease(landlord, unique("D"), 1_000_000L);
        JsonNode result = post("/v1/leases/" + lease + "/settle-deposit", landlord, Map.of("damageFeeVnd", 1_500_000)).body();
        assertThat(result.get("remainingBalanceOwedByTenantVnd").asLong()).isEqualTo(500_000L);
        assertThat(integrity(landlord).get("ok").asBoolean()).isTrue();

        Map<String, Object> bill = jdbc.queryForMap("SELECT id::text, reference_code, kind, total_amount_vnd FROM invoices WHERE lease_id = ?::uuid", lease);
        assertThat(bill).containsEntry("kind", "SETTLEMENT").containsEntry("total_amount_vnd", 500_000L);
        Reply paid = transfer(unique("DMG"), 500_000L, "tra no " + bill.get("reference_code"));
        assertThat(paid.body().get("outcome").asText()).isEqualTo("RECONCILED_FULL");
        assertThat(integrity(landlord).get("ok").asBoolean()).isTrue();
    }

    @Test
    void aPaymentAfterPayingKeepsTheFirstDateAndBecomesCredit() {
        String landlord = login("landlord");
        String lease = newLease(landlord, unique("K"), 0);
        JsonNode invoice = newInvoice(landlord, lease, "2027-01");
        String ref = invoice.get("referenceCode").asText();
        transfer(unique("ONE"), invoice.get("totalAmountVnd").asLong(), ref);
        String path = "/v1/invoices/" + invoice.get("id").asText();
        String paidAt = get(path, landlord).body().get("invoice").get("paidAt").asText();
        assertThat(transfer(unique("TWO"), 200_000L, ref).body().get("overpaymentCreditedVnd").asLong()).isEqualTo(200_000L);
        assertThat(get(path, landlord).body().get("invoice").get("paidAt").asText()).isEqualTo(paidAt);
    }

    @Test
    void theIntegrityCheckNoticesWhatTheTrialBalanceDoesNot() {
        String landlord = login("landlord");
        String lease = newLease(landlord, unique("I"), 0);
        String invoice = newInvoice(landlord, lease, "2027-01").get("id").asText();
        try {
            jdbc.update("UPDATE invoices SET paid_amount_vnd = 1000, status = 'PARTIALLY_PAID' WHERE id = ?::uuid", invoice);
            assertThat(integrity(landlord).get("receivableDiffVnd").asLong()).isEqualTo(1000L);
            assertThat(integrity(landlord).get("ok").asBoolean()).isFalse();
            assertThat(get("/v1/buildings/" + demoBuilding() + "/trial-balance", landlord).body().get("balanced").asBoolean()).isTrue();
        } finally {
            jdbc.update("UPDATE invoices SET paid_amount_vnd = 0, status = 'UNPAID' WHERE id = ?::uuid", invoice);
        }
    }

    private UUID entry(long... debitAndCredit) {
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(s -> {
            jdbc.update("INSERT INTO journal_entries (id, building_id, description, event_type, posted_at) VALUES (?, ?::uuid, 'test', 'TEST', now())", id, demoBuilding());
            for (int i = 0; i < debitAndCredit.length; i += 2) line(id, debitAndCredit[i], debitAndCredit[i + 1]);
        });
        return id;
    }

    private void line(UUID entry, long debit, long credit) {
        jdbc.update("INSERT INTO journal_lines (id, account_code, account_name, debit_vnd, credit_vnd, entry_id) VALUES (gen_random_uuid(), '9999', 'Test', ?, ?, ?)", debit, credit, entry);
    }

    @Test
    void theDatabaseItselfRefusesABrokenLedger() {
        for (long[] lines : new long[][]{{}, {5, 0}, {5, 0, 0, 4}, {5, 5}, {0, 0}, {-5, 0, 0, -5}}) {
            assertThatThrownBy(() -> entry(lines)).as("%d values", lines.length).isInstanceOf(DataAccessException.class);
        }
        UUID id = entry(5, 0, 0, 5);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> { line(id, 7, 0); line(id, 0, 7); })).isInstanceOf(DataAccessException.class);
        for (String change : List.of(
                "UPDATE journal_lines SET debit_vnd = debit_vnd + 1", "DELETE FROM journal_lines", "TRUNCATE journal_lines",
                "UPDATE journal_entries SET description = ''", "DELETE FROM journal_entries", "TRUNCATE journal_entries CASCADE",
                "UPDATE audit_logs SET actor_email = ''", "DELETE FROM audit_logs")) {
            assertThatThrownBy(() -> jdbc.execute(change)).as(change).hasMessageContaining("only takes new rows");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM journal_lines WHERE entry_id = ?", Integer.class, id)).isEqualTo(2);
    }
}
