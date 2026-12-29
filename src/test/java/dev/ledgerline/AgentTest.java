package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.agent.AgentTokens;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Every test treats the agent as an attacker who will ask for anything. */
class AgentTest extends ApiTest {
    @Autowired AgentTokens tokens;

    String shopKey;
    String anaKey;

    @BeforeEach
    void newWallet() {
        shopKey = key;
        anaKey = Ids.next("wk_test");
        tokens.createWallet("Ana", "pm_card_ok", anaKey);
    }

    @Test
    void agentPaysWithinItsLimitsAndNeverSeesTheCard() throws Exception {
        String agent = token(6000, null);
        Reply paid = pay(agent, create(5000));
        assertThat(paid.status()).isEqualTo("SUCCEEDED");
        assertThat(paid.body().toString()).doesNotContain("pm_card");
        assertThat(left(agent)).isEqualTo(1000);
        assertThat(attempts()).containsExactly("ALLOWED");
    }

    @Test
    void refusesOverTheLimit() throws Exception {
        String agent = token(6000, null);
        String tooMuch = create(500_000);
        assertThat(pay(agent, tooMuch).error()).isEqualTo("agent_over_limit");
        assertThat(bankOperations(tooMuch)).isEmpty();
        assertThat(left(agent)).isEqualTo(6000);
        assertThat(attempts()).containsExactly("REFUSED_OVER_LIMIT");
    }

    @Test
    void refusesAnotherShop() throws Exception {
        String agent = token(6000, null);
        newShop();
        String elsewhere = create(1000);
        assertThat(pay(agent, elsewhere).error()).isEqualTo("agent_wrong_shop");
        assertThat(as(agent, () -> get("/agent/v1/payment_intents/" + elsewhere)).code()).isEqualTo(404);
        assertThat(bankOperations(elsewhere)).isEmpty();
    }

    @Test
    void refusesExpiredAndRevokedTokens() throws Exception {
        String agent = token(6000, null);
        String id = create(1000);
        db.sql("UPDATE agent_tokens SET expires_at = now() WHERE id = ?").param(tokenId()).update();
        assertThat(pay(agent, id).error()).isEqualTo("agent_expired");

        String second = token(6000, null);
        assertThat(as(anaKey, () -> post("/wallet/v1/agent_tokens/" + tokenId() + "/revoke", "")).code()).isEqualTo(204);
        assertThat(pay(second, id).error()).isEqualTo("agent_revoked");
        assertThat(bankOperations(id)).isEmpty();
    }

    @Test
    void largePaymentWaitsForAna() throws Exception {
        String agent = token(6000, 4000L);
        String id = create(5000);
        assertThat(pay(agent, id).status()).isEqualTo("REQUIRES_ACTION");
        assertThat(pay(agent, id).code()).as("asking again changes nothing").isEqualTo(409);
        assertThat(bankOperations(id)).isEmpty();

        assertThat(approve(agent, id).code()).as("the agent cannot approve itself").isEqualTo(401);
        String stranger = Ids.next("wk_test");
        tokens.createWallet("Stranger", "pm_card_ok", stranger);
        assertThat(approve(stranger, id).code()).isEqualTo(404);

        assertThat(approve(anaKey, id).status()).isEqualTo("SUCCEEDED");
        assertThat(left(agent)).isEqualTo(1000);
        assertThat(attempts()).containsExactly("ALLOWED_BY_OWNER", "WAITING_FOR_OWNER");
    }

    @Test
    void anaCanSayNoAndRevokingStopsAWaitingPayment() throws Exception {
        String agent = token(6000, 4000L);
        String id = create(5000);
        pay(agent, id);
        assertThat(as(anaKey, () -> post("/wallet/v1/payment_intents/" + id + "/deny", "")).status())
                .isEqualTo("REQUIRES_PAYMENT_METHOD");

        pay(agent, id);
        as(anaKey, () -> post("/wallet/v1/agent_tokens/" + tokenId() + "/revoke", ""));
        assertThat(approve(anaKey, id).error()).isEqualTo("agent_revoked");
        assertThat(bankOperations(id)).isEmpty();
    }

    @Test
    void simultaneousPurchasesCannotPassTheLimit() throws Exception {
        String agent = token(6000, null);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            ids.add(create(1000));
        }
        var next = new AtomicInteger();
        key = agent;
        List<Reply> replies = allAtOnce(20,
                () -> post("/agent/v1/payment_intents/" + ids.get(next.getAndIncrement()) + "/pay", ""));
        key = shopKey;
        assertThat(replies).filteredOn(reply -> reply.status().equals("SUCCEEDED")).hasSize(6);
        assertThat(replies).filteredOn(reply -> reply.error().equals("agent_over_limit")).hasSize(14);
        assertThat(left(agent)).isZero();
    }

    @Test
    void declineAndReleasedHoldGiveTheMoneyBackButATimeoutDoesNot() throws Exception {
        String agent = token(6000, null);
        useCard("pm_card_declined");
        assertThat(pay(agent, create(5000)).status()).isEqualTo("REQUIRES_PAYMENT_METHOD");
        assertThat(left(agent)).isEqualTo(6000);

        useCard("pm_card_ok");
        String held = create("MANUAL");
        pay(agent, held);
        assertThat(left(agent)).isEqualTo(1000);
        post("/" + held + "/cancel", "");
        assertThat(left(agent)).isEqualTo(6000);

        useCard("pm_card_reply_lost");
        assertThat(pay(agent, create(5000)).status()).isEqualTo("PROCESSING");
        assertThat(left(agent)).isEqualTo(1000);
        resolver.resolve(Duration.ZERO);
        assertThat(left(agent)).isEqualTo(1000);
    }

    @Test
    void agentTokenOpensNothingElse() throws Exception {
        String agent = token(6000, null);
        String id = create(1000);
        String newToken = tokenRequest(99_999_999, null);
        assertThat(as(agent, () -> post("/wallet/v1/agent_tokens", newToken)).code()).isEqualTo(401);
        assertThat(as(agent, () -> get("/wallet/v1/agent_tokens")).code()).isEqualTo(401);
        assertThat(as(agent, () -> confirm(id, "pm_card_ok")).code()).isEqualTo(401);
        assertThat(as(agent, () -> get("/v1/balance")).code()).isEqualTo(401);
    }

    @Test
    void payPerRequest() throws Exception {
        String agent = "agt_test_ana"; // the demo agent, because the report belongs to the demo shop
        Reply asked = get("/demo/report");
        assertThat(asked.code()).isEqualTo(402);
        String id = asked.body().path("payment_intent").asString();
        assertThat(as(agent, () -> get("/agent/v1/payment_intents/" + id)).body().has("proof")).isFalse();

        String proof = pay(agent, id).body().path("proof").asString();
        assertThat(report("wrong").error()).isEqualTo("invalid_proof");
        assertThat(allAtOnce(10, () -> report(proof))).filteredOn(reply -> reply.code() == 200).hasSize(1);
        assertThat(report(proof).error()).as("used").isEqualTo("invalid_proof");

        String late = pay(agent, get("/demo/report").body().path("payment_intent").asString())
                .body().path("proof").asString();
        db.sql("UPDATE paid_access SET resource = '/other' WHERE proof = ?").param(late).update();
        assertThat(report(late).error()).as("for something else").isEqualTo("invalid_proof");
        db.sql("UPDATE paid_access SET resource = '/demo/report' WHERE proof = ?").param(late).update();
        db.sql("UPDATE bank_operations SET settled_at = now() - interval '11 minutes' WHERE intent_id = "
                + "(SELECT intent_id FROM paid_access WHERE proof = ?)").param(late).update();
        assertThat(report(late).error()).as("expired").isEqualTo("invalid_proof");
    }

    /** Ana may take an hour to approve. The proof must still work once the money is taken. */
    @Test
    void proofIsValidFromWhenThePaymentSucceeds() throws Exception {
        String agent = "agt_test_ana";
        String id = get("/demo/report").body().path("payment_intent").asString();
        db.sql("UPDATE payment_intents SET created_at = now() - interval '1 hour' WHERE id = ?").param(id).update();

        String proof = pay(agent, id).body().path("proof").asString();
        assertThat(report(proof).code()).isEqualTo(200);
    }

    private interface Call {
        Reply run() throws Exception;
    }

    private Reply as(String otherKey, Call call) throws Exception {
        String before = key;
        key = otherKey;
        try {
            return call.run();
        } finally {
            key = before;
        }
    }

    private Reply pay(String agent, String id) throws Exception {
        return as(agent, () -> post("/agent/v1/payment_intents/" + id + "/pay", ""));
    }

    private Reply approve(String who, String id) throws Exception {
        return as(who, () -> post("/wallet/v1/payment_intents/" + id + "/approve", ""));
    }

    private long left(String agent) throws Exception {
        return as(agent, () -> get("/agent/v1/budget")).body().path("left").asLong();
    }

    private Reply report(String proof) throws Exception {
        return send(request("/demo/report").header("Payment-Proof", proof).GET());
    }

    private String token(long max, Long askMeAbove) throws Exception {
        return as(anaKey, () -> post("/wallet/v1/agent_tokens", tokenRequest(max, askMeAbove)))
                .body().path("secret").asString();
    }

    private String tokenRequest(long max, Long askMeAbove) {
        return "{\"merchant_id\": \"%s\", \"max_amount\": %d, \"currency\": \"usd\", \"expires_at\": \"%s\", \"ask_me_above\": %s}"
                .formatted(merchantId, max, Instant.now().plus(Duration.ofHours(1)), askMeAbove);
    }

    /** The newest token in Ana's wallet. */
    private String tokenId() throws Exception {
        return as(anaKey, () -> get("/wallet/v1/agent_tokens")).body().path(0).path("id").asString();
    }

    private List<String> attempts() throws Exception {
        List<String> decisions = new ArrayList<>();
        as(anaKey, () -> get("/wallet/v1/agent_attempts")).body()
                .forEach(attempt -> decisions.add(attempt.path("decision").asString()));
        return decisions;
    }

    private void useCard(String card) {
        db.sql("UPDATE wallets SET payment_method = ? WHERE key_hash = ?").params(card, Secrets.hash(anaKey)).update();
    }
}
