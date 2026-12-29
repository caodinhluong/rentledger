package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class InputIT extends ApiTestSupport {

    private void refused(String path, String token, Map<String, Object> good, String field, Object... values) {
        for (Object value : values) {
            Map<String, Object> body = new HashMap<>(good);
            body.put(field, value);
            Reply reply = post(path, token, body);
            assertThat(reply.status()).as("%s = %s", field, value).isEqualTo(400);
            assertThat(reply.body().get("error").asText()).isNotBlank();
        }
    }

    @Test
    void aMonthHasOneSpellingAndItsRealLength() {
        String staff = login("landlord");
        String lease = newLease(staff, unique("M"), 0);
        Map<String, Object> good = invoiceRequest(lease, "2028-02");
        refused("/v1/invoices", staff, good, "billingPeriod", null, "", "banana", "2028-2", "202802", "2028-13", "2028-00", "1999-01", "2028-02 ");
        refused("/v1/invoices", staff, good, "daysOccupied", 0, -1, 30, 99);
        refused("/v1/invoices", staff, good, "daysInMonth", 30, 0);
        refused("/v1/invoices", staff, good, "newElecMeter", null, -1, 1e12, "x");
        refused("/v1/invoices", staff, good, "leaseId", null, "x");
        good.put("leaseId", UUID.randomUUID().toString());
        assertThat(post("/v1/invoices", staff, good).status()).isEqualTo(404);
        good.put("leaseId", lease);

        good.put("daysInMonth", 29);
        good.put("daysOccupied", 29);
        JsonNode invoice = post("/v1/invoices", staff, good).body().get("invoice");
        assertThat(invoice.get("rentAmountVnd").asLong()).isEqualTo(RENT);
        Map<String, Object> half = invoiceRequest(lease, "2028-01");
        half.put("daysOccupied", 16);
        invoice = post("/v1/invoices", staff, half).body().get("invoice");
        assertThat(invoice.get("daysInMonth").asInt()).isEqualTo(31);
        assertThat(invoice.get("rentAmountVnd").asLong()).isEqualTo(1_548_000L); // 3,000,000 × 16 / 31
    }

    @Test
    void oneInvoicePerMonthAndOneActiveLeasePerUnitAlsoWhenAskedAtOnce() {
        String staff = login("landlord");
        String unit = unique("O");
        List<Integer> leases = IntStream.range(0, 6).parallel().mapToObj(i -> post("/v1/leases", staff, leaseRequest(unit.toLowerCase(), 0)).status()).sorted().toList();
        assertThat(leases).containsExactly(201, 409, 409, 409, 409, 409);
        String lease = jdbc.queryForObject("SELECT id::text FROM unit_leases WHERE unit_code = ?", String.class, unit);
        List<Integer> bills = IntStream.range(0, 6).parallel().mapToObj(i -> post("/v1/invoices", staff, invoiceRequest(lease, "2027-05")).status()).sorted().toList();
        assertThat(bills).containsExactly(201, 409, 409, 409, 409, 409);
    }

    @Test
    void leasesFeesAndSettlementsRefuseNonsense() {
        String staff = login("landlord");
        Map<String, Object> lease = leaseRequest(unique("L"), 0);
        refused("/v1/leases", staff, lease, "unitCode", null, " ", "X".repeat(21));
        refused("/v1/leases", staff, lease, "tenantName", null, "", "x".repeat(121));
        refused("/v1/leases", staff, lease, "occupants", 0, -1, 51);
        refused("/v1/leases", staff, lease, "monthlyRentVnd", 0, -1, 1e15);
        refused("/v1/leases", staff, lease, "securityDepositVnd", -1);
        refused("/v1/leases", staff, lease, "buildingId", null, "x");
        assertThat(post("/v1/leases", staff, leaseRequest(UUID.randomUUID().toString(), unique("L"), 0)).status()).isEqualTo(404);

        String id = newLease(staff, unique("L"), 0);
        String invoice = newInvoice(staff, id, "2027-01").get("id").asText();
        refused("/v1/invoices/" + invoice + "/apply-late-fee", staff, Map.of(), "customFeeVnd", 0, -1);
        refused("/v1/leases/" + id + "/repay-credit", staff, Map.of("amountVnd", 1), "amountVnd", null, 0, -1, 1e15);
        refused("/v1/leases/" + id + "/repay-credit", staff, Map.of("amountVnd", 1), "note", "x".repeat(501));
        String nothing = "/v1/webhooks/" + UUID.randomUUID() + "/return";
        refused(nothing, staff, Map.of("reason", "x"), "reason", null, "", "x".repeat(501));
        assertThat(post(nothing, staff, Map.of("reason", "x")).status()).isEqualTo(404);
        refused("/v1/invoices/" + invoice + "/void", staff, Map.of(), "reason", "x".repeat(501));
        refused("/v1/leases/" + id + "/settle-deposit", staff, Map.of("damageFeeVnd", 0), "damageFeeVnd", -1, 1e15);
        refused("/v1/leases/" + id + "/settle-deposit", staff, Map.of("damageFeeVnd", 0), "note", "x".repeat(501));
        assertThat(post("/v1/leases/" + id + "/settle-deposit", staff, Map.of("damageFeeVnd", 0, "note", "x".repeat(500))).status()).isEqualTo(200);
    }

    @Test
    void aTransferIsBookedWhateverItsMemoAndOnlyBrokenOnesAreRefused() {
        assertThat(transfer(unique("LONG"), 1000, "chuyen tien ".repeat(200)).body().get("outcome").asText()).isEqualTo("UNMATCHED");
        String tx = unique("SPACE");
        assertThat(transfer(tx, 1000, "x").body().get("deduplicated").asBoolean()).isFalse();
        Reply again = transfer(" " + tx + " ", 1000, "x");
        assertThat(again.body().get("deduplicated").asBoolean()).isTrue();
        assertThat(again.body().get("appliedToInvoiceVnd").asLong()).isZero();
        assertThat(transfer(unique("NUL"), 1000, "a\0b").body().get("outcome").asText()).isEqualTo("UNMATCHED");
        assertThat(transfer(unique("NUL") + "\0", 1000, "x").status()).isEqualTo(400);
        for (String body : List.of("", "null", "[]", "{", "{\"externalTxId\":\"a\"}", "{\"amountVnd\":5}", "{\"externalTxId\":\" \",\"amountVnd\":5}",
                "{\"externalTxId\":\"a\",\"amountVnd\":-5}", "{\"externalTxId\":\"a\",\"amountVnd\":\"x\"}")) {
            assertThat(signed(body).status()).as(body).isIn(400, 401);
        }
    }

    @Test
    void aLongUnitCodeStillGivesACodeThatTheBankMemoIsMatchedWith() {
        String staff = login("landlord");
        String unit = "TOWER A-" + unique("12");
        JsonNode invoice = newInvoice(staff, newLease(staff, unit, 0), "2027-01");
        Reply paid = transfer(unique("REF"), invoice.get("totalAmountVnd").asLong(), "MBVCB.1." + invoice.get("referenceCode").asText().toLowerCase() + " CT");
        assertThat(paid.body().get("outcome").asText()).isEqualTo("RECONCILED_FULL");
    }

    @Test
    void aBatchIsBilledCompletelyOrNotAtAll() {
        String staff = login("landlord");
        String one = newLease(staff, unique("B"), 0);
        String two = newLease(staff, unique("B"), 0);
        String path = "/v1/buildings/" + demoBuilding() + "/batch-bill";
        Map<String, Object> first = Map.of("leaseId", one, "newElecMeter", 0, "newWaterMeter", 0);
        assertThat(post(path, staff, Map.of("billingPeriod", "2027-06", "entries", List.of(first, Map.of("leaseId", two)))).status()).isEqualTo(400);
        assertThat(post(path, staff, Map.of("billingPeriod", "2027-06", "entries", List.of())).status()).isEqualTo(400);
        assertThat(post(path, staff, Map.of("billingPeriod", "2027-06", "entries", List.of(first, first))).status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM invoices WHERE lease_id = ?::uuid", Integer.class, one)).isZero();
        assertThat(post(path, staff, Map.of("billingPeriod", "2027-06", "entries",
                List.of(first, Map.of("leaseId", two, "newElecMeter", 0, "newWaterMeter", 0)))).body().get("count").asInt()).isEqualTo(2);
    }
}
