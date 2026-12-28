package dev.rentledger;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rentledger.security.AuthCrypto;
import dev.rentledger.security.SignInLimiter;
import dev.rentledger.security.TooManyAttemptsException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A session ends when somebody ends it, and nobody guesses a password. */
class SessionIT extends ApiTestSupport {

    private static final String PASSWORD = "a long password";
    @Autowired TransactionTemplate tx;
    @Autowired SignInLimiter limiter;

    @BeforeEach
    @AfterEach
    void forgetAttempts() {
        jdbc.update("DELETE FROM sign_in_attempts");
    }

    private String newAccountant() {
        String email = unique("s").toLowerCase() + "@example.test";
        assertThat(register(email, PASSWORD, invite(login("landlord"), "ACCOUNTANT", null)).status()).isEqualTo(201);
        return email;
    }

    private static String access(JsonNode tokens) {
        return tokens.get("accessToken").asText();
    }

    private Reply refresh(JsonNode tokens) {
        return post("/v1/auth/refresh", null, Map.of("refreshToken", tokens.get("refreshToken").asText()));
    }

    private int works(JsonNode tokens) {
        return get("/v1/auth/me", access(tokens)).status();
    }

    @Test
    void signingOutEndsThisSessionAtOnceAndNoOther() {
        String email = newAccountant();
        JsonNode here = signIn(email, PASSWORD).body();
        JsonNode elsewhere = signIn(email, PASSWORD).body();
        Map<String, Object> token = Map.of("refreshToken", here.get("refreshToken").asText());
        assertThat(post("/v1/auth/logout", null, token).status()).isEqualTo(204);
        assertThat(post("/v1/auth/logout", null, token).status()).isEqualTo(204);
        assertThat(works(here)).isEqualTo(401);
        assertThat(refresh(here).status()).isEqualTo(401);
        assertThat(works(elsewhere)).isEqualTo(200);

        JsonNode third = signIn(email, PASSWORD).body();
        assertThat(post("/v1/auth/logout-everywhere", access(third), null).status()).isEqualTo(204);
        assertThat(List.of(works(elsewhere), works(third), refresh(elsewhere).status())).containsExactly(401, 401, 401);
    }

    @Test
    void aRefreshTokenWorksOnceAndAnOldOneEndsTheSession() throws Exception {
        String email = newAccountant();
        JsonNode first = signIn(email, PASSWORD).body();
        // Tabs at the same moment, or an answer that got lost
        assertThat(together(List.of(() -> refresh(first), () -> refresh(first), () -> refresh(first)))).containsExactly(200, 200, 200);
        JsonNode second = refresh(first).body();
        assertThat(second.get("refreshToken").asText()).isNotEqualTo(first.get("refreshToken").asText());
        assertThat(works(second)).isEqualTo(200);

        String hash = AuthCrypto.sha256(first.get("refreshToken").asText());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE token_hash = ?", Integer.class, hash)).isEqualTo(1);
        jdbc.update("UPDATE refresh_tokens SET used_at = now() - interval '1 minute' WHERE token_hash = ?", hash);
        assertThat(refresh(first).status()).isEqualTo(401);
        assertThat(works(second)).as("also for whoever has the newer one").isEqualTo(401);
        assertThat(refresh(second).status()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE action = 'session.token_reused' AND resource_id = ?", Integer.class, email)).isEqualTo(1);
    }

    @Test
    void aSessionExpiresAndStaysNoLongerThanAMonth() {
        String email = newAccountant();
        JsonNode tokens = signIn(email, PASSWORD).body();
        String mine = " WHERE user_id = (SELECT id FROM app_users WHERE email = '" + email + "')";
        jdbc.update("UPDATE user_sessions SET created_at = now() - interval '29 days', expires_at = now() + interval '1 hour'" + mine);
        JsonNode renewed = refresh(tokens).body();
        assertThat(jdbc.queryForObject("SELECT max(expires_at) < now() + interval '25 hours' FROM user_sessions" + mine, Boolean.class)).isTrue();
        jdbc.update("UPDATE user_sessions SET expires_at = now() - interval '1 second'" + mine);
        assertThat(works(renewed)).isEqualTo(401);
        assertThat(refresh(renewed).status()).isEqualTo(401);
        signIn(email, PASSWORD);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_sessions" + mine, Integer.class)).as("the old ones are gone").isEqualTo(1);
    }

    @Test
    void aNewPasswordEndsEverySessionButTheNewOne() {
        String email = newAccountant();
        JsonNode here = signIn(email, PASSWORD).body();
        JsonNode elsewhere = signIn(email, PASSWORD).body();
        String path = "/v1/auth/password";
        assertThat(post(path, access(here), Map.of("currentPassword", "wrong", "newPassword", "another password")).status()).isEqualTo(400);
        assertThat(post(path, access(here), Map.of("currentPassword", PASSWORD, "newPassword", "short")).status()).isEqualTo(400);
        assertThat(works(elsewhere)).isEqualTo(200);
        Reply changed = post(path, access(here), Map.of("currentPassword", PASSWORD, "newPassword", "another password"));
        assertThat(changed.status()).isEqualTo(200);
        assertThat(List.of(works(here), works(elsewhere), works(changed.body()))).containsExactly(401, 401, 200);
        assertThat(signIn(email, PASSWORD).status()).isEqualTo(401);
        assertThat(signIn(email, "another password").status()).isEqualTo(200);
        assertThat(post(path, login("landlord"), Map.of("currentPassword", "rentledger123", "newPassword", "another password")).status()).as("the demo stays usable").isEqualTo(409);
    }

    @Test
    void somebodyWhoLeftIsOutAtOnceAndComesBackOnlyThroughTheLandlord() {
        String landlord = login("landlord");
        String email = newAccountant();
        JsonNode tokens = signIn(email, PASSWORD).body();
        String id = tokens.get("user").get("id").asText();
        assertThat(get("/v1/accounts", access(tokens)).status()).isEqualTo(403);
        assertThat(post("/v1/accounts/" + id + "/close", access(tokens), null).status()).isEqualTo(403);
        assertThat(post("/v1/accounts/" + id + "/close", landlord, null).body().get("account").get("open").asBoolean()).isFalse();
        assertThat(List.of(works(tokens), refresh(tokens).status(), signIn(email, PASSWORD).status())).containsExactly(401, 401, 401);
        for (JsonNode a : get("/v1/accounts", landlord).body().get("accounts")) {
            assertThat(a.has("passwordHash")).isFalse();
            assertThat(a.get("demo").asBoolean()).isEqualTo(a.get("email").asText().endsWith("@rentledger.dev"));
            if (a.get("email").asText().equals(email)) assertThat(a.get("open").asBoolean()).isFalse();
        }
        assertThat(post("/v1/accounts/" + id + "/reopen", landlord, null).status()).isEqualTo(200);
        assertThat(works(tokens)).as("old sessions do not come back").isEqualTo(401);
        assertThat(signIn(email, PASSWORD).status()).isEqualTo(200);

        String own = get("/v1/auth/me", landlord).body().get("user").get("id").asText();
        assertThat(post("/v1/accounts/" + own + "/close", landlord, null).status()).isEqualTo(409);
        String demo = get("/v1/auth/me", login("tenant")).body().get("user").get("id").asText();
        assertThat(post("/v1/accounts/" + demo + "/close", landlord, null).status()).isEqualTo(409);
    }

    private static final String RESET = "/v1/auth/reset-password";

    private String resetCode(String id) {
        return post("/v1/accounts/" + id + "/reset-code", login("landlord"), null).body().get("code").asText();
    }

    @Test
    void somebodyWhoForgotThePasswordGetsInWithACodeOfTheLandlord() {
        String email = newAccountant();
        JsonNode tokens = signIn(email, PASSWORD).body();
        String id = tokens.get("user").get("id").asText();
        assertThat(post("/v1/accounts/" + id + "/reset-code", access(tokens), null).status()).isEqualTo(403);
        for (int i = 0; i < 10; i++) limiter.attempt("127.0.0.1", email);

        String replaced = resetCode(id);
        String code = resetCode(id);
        assertThat(works(tokens)).as("a code alone changes nothing").isEqualTo(200);
        assertThat(post(RESET, null, Map.of("resetCode", replaced, "newPassword", "another password")).status()).isEqualTo(400);
        assertThat(post(RESET, null, Map.of("resetCode", code, "newPassword", "short")).status()).isEqualTo(400);
        Reply done = post(RESET, null, Map.of("resetCode", code.toLowerCase().replace("-", " "), "newPassword", "another password"));
        assertThat(done.status()).isEqualTo(200);
        assertThat(List.of(works(tokens), works(done.body()))).containsExactly(401, 200);
        assertThat(post(RESET, null, Map.of("resetCode", code, "newPassword", "one more password")).status()).as("works once").isEqualTo(400);
        assertThat(signIn(email, "another password").status()).as("also after too many attempts").isEqualTo(200);
        assertThat(signIn(email, PASSWORD).status()).isEqualTo(401);
        assertThat(jdbc.queryForList("SELECT action FROM audit_logs WHERE resource_id = ? AND action LIKE 'password.%' ORDER BY created_at", String.class, email))
                .containsExactly("password.reset_code_created", "password.reset_code_created", "password.reset");
    }

    @Test
    void aResetCodeEndsWithTheAccountAndWithANewPassword() {
        String landlord = login("landlord");
        JsonNode tokens = signIn(newAccountant(), PASSWORD).body();
        String id = tokens.get("user").get("id").asText();
        String closed = resetCode(id);
        post("/v1/accounts/" + id + "/close", landlord, null);
        assertThat(post("/v1/accounts/" + id + "/reset-code", landlord, null).status()).isEqualTo(409);
        post("/v1/accounts/" + id + "/reopen", landlord, null);
        assertThat(post(RESET, null, Map.of("resetCode", closed, "newPassword", "one more password")).status()).isEqualTo(400);
        String changed = resetCode(id);
        String email = tokens.get("user").get("email").asText();
        JsonNode again = signIn(email, PASSWORD).body();
        assertThat(post("/v1/auth/password", access(again), Map.of("currentPassword", PASSWORD, "newPassword", "another password")).status()).isEqualTo(200);
        assertThat(post(RESET, null, Map.of("resetCode", changed, "newPassword", "one more password")).status()).isEqualTo(400);
        assertThat(signIn(email, "another password").status()).isEqualTo(200);

        // The password of the demo landlord is public
        jdbc.update("UPDATE app_users SET role = 'LANDLORD' WHERE email = ?", email);
        assertThat(post("/v1/accounts/" + id + "/reset-code", landlord, null).status()).as("a landlord").isEqualTo(409);
        jdbc.update("UPDATE app_users SET role = 'ACCOUNTANT' WHERE email = ?", email);
        for (String who : List.of("landlord", "tenant")) {
            String fixed = get("/v1/auth/me", login(who)).body().get("user").get("id").asText();
            assertThat(post("/v1/accounts/" + fixed + "/reset-code", landlord, null).status()).as(who).isEqualTo(409);
        }
    }

    @Test
    void anExpiredResetCodeIsRefusedAndACodeCountsOnceAlsoAtTheSameMoment() throws Exception {
        String email = newAccountant();
        String id = signIn(email, PASSWORD).body().get("user").get("id").asText();
        String code = resetCode(id);
        jdbc.update("UPDATE password_resets SET expires_at = now() - interval '1 second' WHERE user_id = ?::uuid", id);
        assertThat(post(RESET, null, Map.of("resetCode", code, "newPassword", "another password")).status()).isEqualTo(400);
        jdbc.update("UPDATE password_resets SET expires_at = now() + interval '1 minute' WHERE user_id = ?::uuid", id);
        assertThat(together(List.of(
                () -> post(RESET, null, Map.of("resetCode", code, "newPassword", "another password")),
                () -> post(RESET, null, Map.of("resetCode", code, "newPassword", "another password")),
                () -> post(RESET, null, Map.of("resetCode", code, "newPassword", "another password"))))).containsExactlyInAnyOrder(200, 400, 400);
    }

    /** The password was right when it was checked, and then the account changed. */
    @Test
    void aSignInThatWaitedSeesWhatChanged() throws Exception {
        for (String change : List.of("closed_at = now()", "password_hash = '" + AuthCrypto.hashPassword("another password") + "'")) {
            String email = newAccountant();
            try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
                Future<Reply> running = tx.execute(s -> {
                    jdbc.update("UPDATE app_users SET " + change + " WHERE email = ?", email);
                    Future<Reply> started = pool.submit(() -> signIn(email, PASSWORD));
                    assertThatThrownBy(() -> started.get(1500, TimeUnit.MILLISECONDS)).as("has to wait").isInstanceOf(TimeoutException.class);
                    return started;
                });
                assertThat(running.get(20, TimeUnit.SECONDS).status()).as(change).isEqualTo(401);
            }
        }
    }

    @Test
    void anEarlierPasswordHashIsReplacedWhenItsOwnerSignsIn() throws Exception {
        String email = newAccountant();
        String earlier = "pbkdf2$000102030405060708090a0b0c0d0e0f$e20f5b0bff82c37675e023924d7997bcfbbf502629695e573cb2f27a05030bd0";
        jdbc.update("UPDATE app_users SET password_hash = ? WHERE email = ?", earlier, email);
        assertThat(signIn(email, "wrong password").status()).isEqualTo(401);
        assertThat(together(List.of(() -> signIn(email, PASSWORD), () -> signIn(email, PASSWORD)))).containsExactly(200, 200);
        assertThat(jdbc.queryForObject("SELECT password_hash FROM app_users WHERE email = ?", String.class, email)).startsWith("pbkdf2$600000$");
        assertThat(signIn(email, PASSWORD).status()).isEqualTo(200);
    }

    @Test
    void tenWrongPasswordsAreEnoughAlsoAllAtOnce() throws Exception {
        String email = newAccountant();
        String other = newAccountant();
        List<Callable<Reply>> guesses = new ArrayList<>();
        for (int i = 0; i < 16; i++) guesses.add(() -> signIn(email, "guess"));
        assertThat(together(guesses).stream().filter(s -> s == 401)).hasSize(10);
        Reply blocked = signIn(email.toUpperCase(), PASSWORD);
        assertThat(blocked.status()).as("even the right one").isEqualTo(429);
        assertThat(blocked.body().get("error").asText()).contains("15 minutes");
        assertThat(signIn(other, PASSWORD).status()).isEqualTo(200);
        assertThat(signIn(unique("nobody") + "@example.test", "guess").status()).isEqualTo(401);

        jdbc.update("UPDATE sign_in_attempts SET window_ends = now() - interval '1 second'");
        assertThat(signIn(email, PASSWORD).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sign_in_attempts WHERE attempts > 0", Integer.class)).isZero();
    }

    @Test
    void theLimitFollowsTheNetworkAndNotTheAccount() {
        for (int i = 0; i < 10; i++) limiter.attempt("2001:db8:1:2::" + i, "a@example.test");
        assertThatThrownBy(() -> limiter.attempt("2001:db8:1:2:ffff::1", "a@example.test")).isInstanceOf(TooManyAttemptsException.class);
        limiter.attempt("2001:db8:1:3::1", "a@example.test");
        limiter.attempt("203.0.113.7", "a@example.test"); // its owner, from somewhere else

        for (int i = 0; i < 50; i++) limiter.attempt("203.0.113.9", "p" + i + "@example.test");
        assertThatThrownBy(() -> limiter.attempt("203.0.113.9", "one-more@example.test")).isInstanceOf(TooManyAttemptsException.class);
    }

    @Test
    void guessingTheCurrentPasswordIsLimitedToo() {
        JsonNode tokens = signIn(newAccountant(), PASSWORD).body();
        Map<String, Object> body = Map.of("currentPassword", "guess", "newPassword", "another password");
        for (int i = 0; i < 10; i++) assertThat(post("/v1/auth/password", access(tokens), body).status()).isEqualTo(400);
        assertThat(post("/v1/auth/password", access(tokens), body).status()).isEqualTo(429);
        assertThat(works(tokens)).isEqualTo(200);
    }

    /** Hibernate writes the whole row. Without the lock a code would reopen the account. */
    @Test
    void redeemingACodeDoesNotReopenAnAccount() throws Exception {
        String landlord = login("landlord");
        String lease = newLease(landlord, unique("R"), 0);
        String email = unique("r").toLowerCase() + "@example.test";
        JsonNode tokens = register(email, PASSWORD, invite(landlord, "TENANT", lease)).body();
        String code = invite(landlord, "TENANT", lease);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            tx.executeWithoutResult(s -> {
                jdbc.update("UPDATE app_users SET closed_at = now() WHERE email = ?", email);
                Future<Reply> started = pool.submit(() -> post("/v1/auth/redeem", access(tokens), Map.of("inviteCode", code)));
                assertThatThrownBy(() -> started.get(700, TimeUnit.MILLISECONDS)).as("has to wait").isInstanceOf(TimeoutException.class);
            });
        }
        assertThat(jdbc.queryForObject("SELECT closed_at IS NOT NULL FROM app_users WHERE email = ?", Boolean.class, email)).isTrue();
    }
}
