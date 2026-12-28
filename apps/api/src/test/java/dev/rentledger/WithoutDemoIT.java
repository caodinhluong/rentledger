package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rentledger.config.AdminBootstrap;
import dev.rentledger.security.AuthCrypto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** On a database that may have been a demo before. */
@TestPropertySource(properties = {
        "rentledger.demo=false",
        "rentledger.admin-email= Owner@Example.test ",
        "rentledger.admin-password=a password for this test",
        "rentledger.reset-code-for=OWNER@example.test"
})
@ExtendWith(OutputCaptureExtension.class)
class WithoutDemoIT extends ApiTestSupport {

    @Autowired AdminBootstrap bootstrap;
    @Autowired ApplicationContext context;

    @Test
    void aLandlordWhoForgotThePasswordFindsACodeInTheLog(CapturedOutput output) {
        bootstrap.run(null);
        // The last one: the start itself wrote one too, and a new code replaces the one before
        Matcher log = Pattern.compile("(?s).*Reset code for owner@example.test: (\\S+)").matcher(output.getOut());
        assertThat(log.find()).isTrue();
        // The same password again, because the other tests need it
        Map<String, String> body = Map.of("resetCode", log.group(1), "newPassword", "a password for this test");
        assertThat(post("/v1/auth/reset-password", null, body).body().get("user").get("role").asText()).isEqualTo("LANDLORD");
        assertThat(post("/v1/auth/reset-password", null, body).status()).isEqualTo(400);
    }

    @Test
    void healthWaitsForTheFirstAccounts() {
        AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
        assertThat(get("/health", null).status()).isEqualTo(503);
        AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
        assertThat(get("/health", null).status()).isEqualTo(200);
    }

    @Test
    void demoAccountsDocumentationAndSimulatedMoneyAreGone() {
        assertThat(get("/health", null).body().get("demo").asBoolean()).isFalse();
        jdbc.update("INSERT INTO app_users (id, created_at, email, name, role, password_hash) VALUES (gen_random_uuid(), now(), ?, 'Demo', 'LANDLORD', ?) ON CONFLICT DO NOTHING",
                "landlord@rentledger.dev", AuthCrypto.hashPassword("rentledger123"));
        assertThat(signIn("landlord@rentledger.dev", "rentledger123").status()).isEqualTo(401);
        String owner = signIn("owner@example.test", "a password for this test").body().get("accessToken").asText();
        assertThat(post("/v1/webhooks/simulate", owner, Map.of("externalTxId", "x", "amountVnd", 1000)).status()).isEqualTo(404);
        assertThat(get("/openapi.json", null).status()).isEqualTo(404);
    }

    @Test
    void theFirstLandlordSetsUpABuilding() {
        String owner = signIn("owner@example.test", "a password for this test").body().get("accessToken").asText();
        Map<String, Object> building = new HashMap<>(Map.of(
                "name", unique("House "), "address", "1 Street", "bankBin", "970436", "bankName", "VCB",
                "bankAccountNo", "0011223344", "bankAccountName", "OWNER", "waterPriceVnd", 20_000, "serviceFeePerPersonVnd", 0));
        Reply created = post("/v1/buildings", owner, building);
        assertThat(created.status()).isEqualTo(201);
        String id = created.body().get("building").get("id").asText();
        JsonNode overview = get("/v1/buildings/" + id + "/overview", owner).body();
        assertThat(overview.get("leases")).isEmpty();
        assertThat(overview.get("integrity").get("ok").asBoolean()).isTrue();

        // A transfer from before the first building is in no ledger yet. Matching it books it
        String tx = unique("EARLY");
        jdbc.update("""
                INSERT INTO bank_webhook_events (id, external_tx_id, bank_code, amount_vnd, raw_memo, outcome, overpayment_vnd, received_at)
                VALUES (gen_random_uuid(), ?, 'MB', 1000000, 'tien phong', 'UNMATCHED', 0, now())""", tx);
        Map<String, Object> lease = leaseRequest(unique("E"), 0);
        lease.put("buildingId", id);
        String leaseId = post("/v1/leases", owner, lease).body().get("lease").get("id").asText();
        String invoice = newInvoice(owner, leaseId, "2027-01").get("id").asText();
        String event = jdbc.queryForObject("SELECT id::text FROM bank_webhook_events WHERE external_tx_id = ?", String.class, tx);
        assertThat(post("/v1/webhooks/" + event + "/manual-match", owner, Map.of("invoiceId", invoice)).status()).isEqualTo(200);
        assertThat(integrity(owner, id).get("ok").asBoolean()).isTrue();

        for (Map.Entry<String, Object> wrong : Map.<String, Object>of("bankBin", "97043", "bankAccountNo", "12 34", "name", " ").entrySet()) {
            Map<String, Object> bad = new HashMap<>(building);
            bad.put(wrong.getKey(), wrong.getValue());
            Reply refused = post("/v1/buildings", owner, bad);
            assertThat(refused.status()).as(wrong.getKey()).isEqualTo(400);
            assertThat(refused.body().get("error").asText()).startsWith(wrong.getKey());
        }
    }
}
