package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rentledger.config.AdminBootstrap;
import dev.rentledger.security.AuthCrypto;
import dev.rentledger.security.AuthService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import java.util.UUID;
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

    private static final String DEMO = "landlord@rentledger.dev";

    @Autowired AdminBootstrap bootstrap;
    @Autowired AuthService auth;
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

    /** The other tests, on the same database, expect that there is one landlord. */
    @BeforeEach
    void comeBack() {
        jdbc.update("UPDATE app_users SET closed_at = NULL WHERE email = 'owner@example.test'");
    }

    @AfterEach
    void leave() {
        jdbc.update("UPDATE app_users SET closed_at = now() WHERE email = 'owner@example.test'");
    }

    @Test
    void healthWaitsForTheFirstAccounts() {
        AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
        assertThat(get("/health", null).status()).isEqualTo(503);
        AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
        assertThat(get("/health", null).status()).isEqualTo(200);
    }

    private void demoLandlordExists() {
        jdbc.update("""
                WITH o AS (INSERT INTO organizations (id) VALUES (gen_random_uuid()) RETURNING id)
                INSERT INTO app_users (id, created_at, email, name, role, password_hash, organization_id)
                SELECT gen_random_uuid(), now(), ?, 'Demo', 'LANDLORD', ?, id FROM o ON CONFLICT DO NOTHING""",
                DEMO, AuthCrypto.hashPassword("rentledger123"));
    }

    @Test
    void demoAccountsDocumentationAndSimulatedMoneyAreGone() {
        assertThat(get("/health", null).body().get("demo").asBoolean()).isFalse();
        demoLandlordExists();
        assertThat(signIn(DEMO, "rentledger123").status()).isEqualTo(401);
        String owner = signIn("owner@example.test", "a password for this test").body().get("accessToken").asText();
        assertThat(post("/v1/webhooks/simulate", owner, Map.of("externalTxId", "x", "amountVnd", 1000)).status()).isEqualTo(404);
        assertThat(get("/openapi.json", null).status()).isEqualTo(404);
    }

    /** During a demo everybody can sign in as landlord and invite themselves. */
    @Test
    void onlyIfNobodyCanSignInANewLandlordTakesOverWhatIsThere() {
        String next = unique("next").toLowerCase() + "@example.test";
        String later = unique("next").toLowerCase() + "@example.test";
        String stranger = unique("s").toLowerCase() + "@example.test";
        String password = "a password for this test";
        String organization = "SELECT organization_id FROM app_users WHERE email = ?";
        demoLandlordExists();
        UUID demo = jdbc.queryForObject(organization, UUID.class, DEMO);
        UUID oldest = jdbc.queryForObject("SELECT id FROM organizations ORDER BY created_at, id LIMIT 1", UUID.class);
        try {
            String owner = signIn("owner@example.test", password).body().get("accessToken").asText();
            assertThat(jdbc.queryForObject(organization, UUID.class, "owner@example.test")).isEqualTo(oldest);
            String token = register(stranger, password, invite(owner, "ACCOUNTANT", null)).body().get("accessToken").asText();
            String open = invite(owner, "ACCOUNTANT", null);
            jdbc.update("UPDATE app_users SET organization_id = ? WHERE email = ?", oldest, DEMO);
            assertThat(post("/v1/sepay-connection", owner, null).status()).isEqualTo(201);

            auth.createLandlord(next, password);
            assertThat(jdbc.queryForObject(organization, UUID.class, next)).isNotEqualTo(oldest);
            assertThat(get("/v1/auth/me", token).status()).as("somebody else came").isEqualTo(200);
            assertThat(get("/v1/sepay-connection", owner).body().get("connection").isNull()).isFalse();

            leave();
            jdbc.update("UPDATE app_users SET closed_at = now() WHERE email = ?", next);
            auth.createLandlord(later, password);
            assertThat(jdbc.queryForObject(organization, UUID.class, later)).isEqualTo(oldest);
            assertThat(get("/v1/auth/me", token).status()).as("whoever came during the demo").isEqualTo(401);
            assertThat(signIn(stranger, password).status()).isEqualTo(401);
            assertThat(register(unique("s").toLowerCase() + "@example.test", password, open).status()).as("an invitation of the demo").isEqualTo(400);
            String landlord = signIn(later, password).body().get("accessToken").asText();
            assertThat(get("/v1/sepay-connection", landlord).body().get("connection").isNull()).as("a key of the demo").isTrue();
            assertThat(get("/v1/audit-logs", landlord).body().get("logs").findValuesAsText("resourceId")).contains(stranger);
        } finally {
            jdbc.update("UPDATE app_users SET closed_at = now() WHERE email IN (?, ?)", next, later);
            jdbc.update("UPDATE app_users SET organization_id = ? WHERE email = ?", demo, DEMO);
        }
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
                INSERT INTO bank_webhook_events (id, external_tx_id, bank_code, amount_vnd, raw_memo, outcome, overpayment_vnd, received_at, organization_id)
                SELECT gen_random_uuid(), ?, 'MB', 1000000, 'tien phong', 'UNMATCHED', 0, now(), organization_id FROM buildings WHERE id = ?::uuid""", tx, id);
        Map<String, Object> lease = leaseRequest(id, unique("E"), 0);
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
