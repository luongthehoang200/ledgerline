package dev.ledgerline.demo;

import dev.ledgerline.agent.AgentTokens;
import dev.ledgerline.merchant.Merchants;
import dev.ledgerline.webhook.Webhooks;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * The people in the demo: Ben's bookshop, a dishonest shop, and Ana, whose
 * agent may spend $60 at Ben's but must ask above $40. The keys are public, so
 * this must never run on a real server.
 */
@Component
@ConditionalOnProperty("ledgerline.demo")
class DemoData implements ApplicationRunner {
    private final Merchants merchants;
    private final AgentTokens agentTokens;
    private final Webhooks webhooks;
    private final String webhookUrl;

    private String bensShopId;
    private String webhookSecret;

    DemoData(Merchants merchants, AgentTokens agentTokens, Webhooks webhooks,
            @Value("http://localhost:${server.port:8080}/demo/webhooks") String webhookUrl) {
        this.merchants = merchants;
        this.agentTokens = agentTokens;
        this.webhooks = webhooks;
        this.webhookUrl = webhookUrl;
    }

    @Override
    public void run(ApplicationArguments args) {
        bensShopId = merchants.create("Ben's Books", "sk_test_ben");
        merchants.create("Totally Legit Deals", "sk_test_scam");
        webhookSecret = webhooks.register(bensShopId, webhookUrl).secret();
        String ana = agentTokens.createWallet("Ana", "pm_card_ok", "wk_test_ana");
        agentTokens.create(ana, bensShopId, "agt_test_ana", "usd", 6000, 4000L, Instant.now().plus(Duration.ofDays(1)));
    }

    String bensShopId() {
        return bensShopId;
    }

    String webhookSecret() {
        return webhookSecret;
    }
}
