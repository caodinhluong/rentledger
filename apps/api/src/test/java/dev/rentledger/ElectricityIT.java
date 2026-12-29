package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ElectricityIT extends ApiTestSupport {

    private Map<String, Object> lease(String quota, int people) {
        Map<String, Object> body = leaseRequest(unique("E"), 0);
        body.put("occupants", people);
        if (quota != null) body.put("electricityQuota", quota);
        return body;
    }

    private JsonNode create(String quota, int people) {
        return post("/v1/leases", login("landlord"), lease(quota, people)).body().get("lease");
    }

    private Reply bill(String lease, String period, Integer days, int meter) {
        Map<String, Object> body = invoiceRequest(lease, period);
        body.put("newElecMeter", meter);
        if (days != null) body.put("daysOccupied", days);
        return post("/v1/invoices", login("accountant"), body);
    }

    private JsonNode tiers(JsonNode invoice) throws Exception {
        return mapper.readTree(invoice.get("elecBreakdownJson").asText());
    }

    private long electricityOf(String lease, String period, int meter) {
        return bill(lease, period, null, meter).body().get("invoice").get("elecAmountVnd").asLong();
    }

    @Test
    void aBillTakesThePricesOfItsMonthAndShowsTheVat() throws Exception {
        String lease = create(null, 2).get("id").asText();
        JsonNode invoice = bill(lease, "2026-12", null, 265).body().get("invoice");
        assertThat(invoice.get("elecAmountVnd").asLong()).isEqualTo(655_679L);
        assertThat(invoice.get("elecVatVnd").asLong()).isEqualTo(48_569L);
        assertThat(invoice.get("elecVatPercent").asInt()).isEqualTo(8);
        assertThat(invoice.get("totalAmountVnd").asLong()).isEqualTo(RENT + 300_000L + 655_679L);
        assertThat(tiers(invoice).findValuesAsText("decision")).containsOnly("2892/QĐ-BCT").hasSize(3);
        assertThat(jdbc.queryForObject("""
                SELECT l.credit_vnd FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
                WHERE e.invoice_id = ?::uuid AND l.account_code = '4200'""", Long.class, invoice.get("id").asText())).isEqualTo(955_679L);

        assertThat(electricityOf(lease, "2026-10", 265 + 430)).isEqualTo(1_272_564L);
        assertThat(electricityOf(lease, "2027-01", 265 + 430 + 265)).isEqualTo(667_821L);
        assertThat(integrity(login("landlord")).get("ok").asBoolean()).isTrue();
        assertThat(bill(lease, "2023-10", null, 1000).status()).as("before the first known price").isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT last_elec_meter FROM unit_leases WHERE id = ?::uuid", Integer.class, lease)).isEqualTo(960);
    }

    @Test
    void theLeaseSaysWhichQuotaCounts() {
        String landlord = login("landlord");
        JsonNode shared = create("PER_PERSON", 1);
        assertThat(shared.get("electricityQuota").asText()).isEqualTo("PER_PERSON");
        // 25, 25, 50, 75 and 25 kWh
        long net = 25 * 1901 + 25 * 2289 + 50 * 2894 + 75 * 3456 + 25 * 3844;
        assertThat(electricityOf(shared.get("id").asText(), "2026-12", 200)).isEqualTo(net + Math.round(net * 0.08));
        assertThat(electricityOf(create("UNDECLARED", 1).get("id").asText(), "2026-12", 200)).isEqualTo(494_424L);
        assertThat(create(null, 1).get("electricityQuota").asText()).as("earlier clients do not send it").isEqualTo("HOUSEHOLD");

        Map<String, Object> wrong = lease("FREE", 1);
        assertThat(post("/v1/leases", landlord, wrong).status()).isEqualTo(400);

        Map<String, Object> change = new HashMap<>(Map.of("tenantName", "Lan", "occupants", 1, "monthlyRentVnd", RENT, "securityDepositVnd", 0,
                "lastElecMeter", 200, "lastWaterMeter", 0));
        String path = "/v1/leases/" + shared.get("id").asText();
        change.put("version", version(shared));
        assertThat(call(HttpMethod.PUT, path, landlord, change).body().get("lease").get("electricityQuota").asText()).as("not sent, not changed").isEqualTo("PER_PERSON");
        change.put("version", version(shared));
        change.put("electricityQuota", "HOUSEHOLD");
        assertThat(call(HttpMethod.PUT, path, landlord, change).body().get("lease").get("electricityQuota").asText()).isEqualTo("HOUSEHOLD");
        assertThat(electricityOf(shared.get("id").asText(), "2027-01", 300)).isEqualTo(209_110L);
        assertThat(jdbc.queryForObject("SELECT detail FROM audit_logs WHERE action = 'lease.updated' AND resource_id = ? ORDER BY created_at DESC LIMIT 1", String.class,
                shared.get("unitCode").asText())).contains("electricity=PER_PERSON", "electricity=HOUSEHOLD");
    }

    private long version(JsonNode lease) {
        return jdbc.queryForObject("SELECT version FROM unit_leases WHERE id = ?::uuid", Long.class, lease.get("id").asText());
    }

    /** The price changed on 10 May 2025. Who moves in lives there at the end of the month, who leaves at its beginning. */
    @Test
    void partOfAMonthWithAPriceChangeCountsTheRightDays() throws Exception {
        String lease = create("HOUSEHOLD", 1).get("id").asText();
        JsonNode movedIn = bill(lease, "2025-05", 22, 100).body().get("invoice");
        assertThat(tiers(movedIn).findValuesAsText("decision")).containsOnly("1279/QĐ-BCT");
        assertThat(post("/v1/invoices/" + movedIn.get("id").asText() + "/void", login("landlord"), Map.of("reason", "again")).status()).isEqualTo(200);
        assertThat(tiers(bill(lease, "2025-05", 22, 100).body().get("invoice")).findValuesAsText("decision")).as("the voided bill does not count").containsOnly("1279/QĐ-BCT");

        // A later bill does not make it a tenant who leaves
        bill(lease, "2025-06", null, 100);
        String again = jdbc.queryForObject("SELECT id::text FROM invoices WHERE lease_id = ?::uuid AND billing_period = '2025-05' AND status = 'UNPAID'", String.class, lease);
        assertThat(post("/v1/invoices/" + again + "/void", login("landlord"), Map.of("reason", "again")).status()).isEqualTo(200);
        assertThat(tiers(bill(lease, "2025-05", 22, 200).body().get("invoice")).findValuesAsText("decision")).as("a later bill exists").containsOnly("1279/QĐ-BCT");

        String leaving = create("HOUSEHOLD", 1).get("id").asText();
        bill(leaving, "2025-04", null, 0);
        assertThat(tiers(bill(leaving, "2025-05", 9, 100).body().get("invoice")).findValuesAsText("decision")).containsOnly("2699/QĐ-BCT");
        String whole = create("HOUSEHOLD", 1).get("id").asText();
        assertThat(tiers(bill(whole, "2025-05", null, 155).body().get("invoice")).findValuesAsText("decision")).contains("2699/QĐ-BCT", "1279/QĐ-BCT");
    }

    @Test
    void newPricesCountFromTheirDayAndAMistakeInThemStopsOnlyLaterBills() {
        String lease = create("HOUSEHOLD", 1).get("id").asText();
        try {
            jdbc.update("INSERT INTO electricity_prices (effective_from, decision, over_kwh, price_vnd) VALUES ('2049-01-01', 'next', 0, 5000), ('2049-02-01', 'typo', 100, 5000)");
            assertThat(electricityOf(lease, "2048-12", 100)).isEqualTo(209_110L);
            assertThat(electricityOf(lease, "2049-01", 200)).isEqualTo(550_000L);
            assertThat(bill(lease, "2049-02", null, 300).status()).isEqualTo(409);
        } finally {
            jdbc.update("DELETE FROM electricity_prices WHERE effective_from >= '2049-01-01'");
        }
    }

    @Test
    void aFlatPriceStaysAsAgreed() {
        String building = jdbc.queryForObject("""
                INSERT INTO buildings SELECT (jsonb_populate_record(b, jsonb_build_object('id', gen_random_uuid(), 'use_evn_progressive', false, 'flat_elec_price_vnd', 3500))).*
                FROM buildings b WHERE id = ?::uuid RETURNING id::text""", String.class, demoBuilding());
        String lease = post("/v1/leases", login("landlord"), leaseRequest(building, unique("F"), 0)).body().get("lease").get("id").asText();
        JsonNode invoice = bill(lease, "2026-12", null, 100).body().get("invoice");
        assertThat(invoice.get("elecAmountVnd").asLong()).isEqualTo(350_000L);
        assertThat(invoice.get("elecVatPercent").isNull()).isTrue();
        assertThat(invoice.get("elecVatVnd").asLong()).isZero();
    }
}
