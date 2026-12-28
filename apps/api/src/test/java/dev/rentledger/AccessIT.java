package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class AccessIT extends ApiTestSupport {

    private String invite(String landlord, String role, String leaseId) {
        Map<String, Object> body = new HashMap<>();
        body.put("role", role);
        body.put("leaseId", leaseId);
        Reply reply = post("/v1/invitations", landlord, body);
        assertThat(reply.status()).isEqualTo(201);
        return reply.body().get("code").asText();
    }

    private Reply register(String code) {
        Map<String, Object> body = new HashMap<>(Map.of("name", "New person", "email", unique("p") + "@example.test", "password", "a long password"));
        body.put("inviteCode", code);
        body.put("unitCode", "P101"); // what earlier releases believed
        return post("/v1/auth/register", null, body);
    }

    private JsonNode overview(String token) {
        return get("/v1/buildings/" + demoBuilding() + "/overview", token).body();
    }

    @Test
    void nobodyRegistersWithoutAnInvitation() {
        assertThat(register(null).status()).isEqualTo(400);
        assertThat(register("").status()).isEqualTo(400);
        assertThat(register("AAAA-BBBB-CCCC-DDDD").status()).isEqualTo(400);
    }

    @Test
    void onlyTheLandlordInvitesAndOnlyIntoActiveLeases() {
        String landlord = login("landlord");
        String lease = newLease(landlord, unique("A"), 0);
        for (String who : List.of("accountant", "tenant")) {
            assertThat(post("/v1/invitations", login(who), Map.of("role", "TENANT", "leaseId", lease)).status()).isEqualTo(403);
        }
        assertThat(post("/v1/invitations", landlord, Map.of("role", "TENANT")).status()).isEqualTo(400);
        assertThat(post("/v1/invitations", landlord, Map.of("role", "ACCOUNTANT", "leaseId", lease)).status()).isEqualTo(400);
        assertThat(post("/v1/invitations", landlord, Map.of("role", "LANDLORD")).status()).isEqualTo(400);

        String code = invite(landlord, "TENANT", lease);
        assertThat(post("/v1/leases/" + lease + "/settle-deposit", landlord, Map.of("damageFeeVnd", 0)).status()).isEqualTo(200);
        assertThat(register(code).status()).isEqualTo(400);
        assertThat(post("/v1/invitations", landlord, Map.of("role", "TENANT", "leaseId", lease)).status()).isEqualTo(409);
    }

    @Test
    void anInvitationWorksOnceAndNotForever() {
        String landlord = login("landlord");
        String lease = newLease(landlord, unique("A"), 0);
        String code = invite(landlord, "TENANT", lease);
        List<Integer> replies = IntStream.range(0, 6).parallel().mapToObj(i -> register(code.toLowerCase().replace("-", " ")).status()).sorted().toList();
        assertThat(replies).containsExactly(201, 400, 400, 400, 400, 400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_users WHERE lease_id = ?::uuid", Integer.class, lease)).isEqualTo(1);

        String late = invite(landlord, "TENANT", lease);
        jdbc.update("UPDATE invitations SET expires_at = now() - interval '1 minute' WHERE used_at IS NULL AND lease_id = ?::uuid", lease);
        assertThat(register(late).status()).isEqualTo(400);
        assertThat(jdbc.queryForList("SELECT code_hash FROM invitations", String.class)).noneMatch(h -> h.contains(code));
    }

    @Test
    void aTenantSeesTheirLeaseAndNeitherTheirPredecessorNorTheHouse() {
        String landlord = login("landlord");
        String unit = unique("A");
        String before = newLease(landlord, unit, 0);
        String oldInvoice = newInvoice(landlord, before, "2027-01").get("id").asText();
        String oldTenant = register(invite(landlord, "TENANT", before)).body().get("accessToken").asText();
        post("/v1/leases/" + before + "/settle-deposit", landlord, Map.of("damageFeeVnd", 0));

        String now = newLease(landlord, unit, 0);
        String invoice = newInvoice(landlord, now, "2027-02").get("id").asText();
        Reply registered = register(invite(landlord, "TENANT", now));
        assertThat(registered.body().get("user").get("unitCode").asText()).isEqualTo(unit);
        String tenant = registered.body().get("accessToken").asText();

        JsonNode mine = overview(tenant);
        assertThat(mine.get("leases").findValuesAsText("id")).containsExactly(now);
        assertThat(mine.get("invoices").findValuesAsText("id")).containsExactly(invoice);
        assertThat(get("/v1/invoices/" + invoice, tenant).status()).isEqualTo(200);
        assertThat(get("/v1/invoices/" + oldInvoice, tenant).status()).isEqualTo(403);
        assertThat(overview(oldTenant).get("invoices").findValuesAsText("id")).containsExactly(oldInvoice);
        for (String path : List.of("/trial-balance", "/ledger-integrity", "/ledger.csv")) {
            assertThat(get("/v1/buildings/" + demoBuilding() + path, tenant).status()).isEqualTo(403);
        }
    }

    @Test
    void anAccountWithoutLeaseSeesNothingUntilItRedeemsACode() {
        String landlord = login("landlord");
        String unit = unique("A");
        String lease = newLease(landlord, unit, 0);
        String tenant = register(invite(landlord, "TENANT", lease)).body().get("accessToken").asText();
        // Like an account of an earlier release. The token stays the same.
        jdbc.update("UPDATE app_users SET lease_id = NULL, unit_code = ? WHERE lease_id = ?::uuid", unit, lease);
        assertThat(get("/v1/buildings", tenant).body().get("buildings")).isEmpty();
        assertThat(get("/v1/buildings/" + demoBuilding() + "/overview", tenant).status()).isEqualTo(404);

        assertThat(post("/v1/auth/redeem", tenant, Map.of("inviteCode", invite(landlord, "ACCOUNTANT", null))).status()).isEqualTo(400);
        assertThat(post("/v1/auth/redeem", landlord, Map.of("inviteCode", invite(landlord, "TENANT", lease))).status()).isEqualTo(400);
        Reply redeemed = post("/v1/auth/redeem", tenant, Map.of("inviteCode", invite(landlord, "TENANT", lease)));
        assertThat(redeemed.body().get("user").get("unitCode").asText()).isEqualTo(unit);
        assertThat(overview(tenant).get("leases")).hasSize(1);
    }

    @Test
    void anInvitedAccountantWorksAndLosesTheRightsAtOnce() {
        String landlord = login("landlord");
        Reply registered = register(invite(landlord, "ACCOUNTANT", null));
        String token = registered.body().get("accessToken").asText();
        assertThat(get("/v1/audit-logs", token).status()).isEqualTo(200);
        jdbc.update("UPDATE app_users SET role = 'TENANT' WHERE id = ?::uuid", registered.body().get("user").get("id").asText());
        assertThat(get("/v1/audit-logs", token).status()).isEqualTo(403);
    }

    @Test
    void aTokenInTheAddressIsNotAccepted() {
        String landlord = login("landlord");
        assertThat(get("/v1/buildings", landlord).status()).isEqualTo(200);
        assertThat(get("/v1/buildings?token=" + landlord, null).status()).isEqualTo(401);
    }

    @Test
    void aSimulatedTransferLeavesATrace() {
        String tx = unique("SIM");
        assertThat(post("/v1/webhooks/simulate", login("accountant"), Map.of("externalTxId", tx, "amountVnd", 1000, "memo", "x")).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT actor_email FROM audit_logs WHERE action = 'webhook.simulated' AND resource_id = ?", String.class, tx))
                .isEqualTo("accountant@rentledger.dev");
    }
}
