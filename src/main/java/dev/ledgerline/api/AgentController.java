package dev.ledgerline.api;

import static dev.ledgerline.api.ApiKeyInterceptor.AGENT_TOKEN_ID;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.ledgerline.agent.AgentPayments;
import dev.ledgerline.agent.AgentToken;
import dev.ledgerline.agent.AgentTokens;
import dev.ledgerline.merchant.Merchants;
import dev.ledgerline.payment.PaymentIntent;
import dev.ledgerline.payment.PaymentService;
import dev.ledgerline.payment.PaymentStatus;
import dev.ledgerline.paywall.Paywall;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The only things an AI agent can do: look at a payment, pay it, and check its budget. */
@RestController
@RequestMapping("/agent/v1")
class AgentController {
    private final AgentTokens tokens;
    private final AgentPayments agentPayments;
    private final PaymentService payments;
    private final Merchants merchants;
    private final Paywall paywall;

    AgentController(AgentTokens tokens, AgentPayments agentPayments, PaymentService payments, Merchants merchants,
            Paywall paywall) {
        this.tokens = tokens;
        this.agentPayments = agentPayments;
        this.payments = payments;
        this.merchants = merchants;
        this.paywall = paywall;
    }

    /** Leaves out the card. The proof appears once this agent has paid for something behind a 402. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Payment(String id, String shop, long amount, String currency, PaymentStatus status, String lastError,
            String proof) {}

    record Budget(String shop, String currency, long left, Long askOwnerAbove, Instant expiresAt, boolean revoked) {}

    @GetMapping("/budget")
    Budget budget(@RequestAttribute(AGENT_TOKEN_ID) String tokenId) {
        AgentToken token = tokens.find(tokenId).orElseThrow();
        return new Budget(shop(token.merchantId()), token.currency(), token.maxAmount() - token.used(),
                token.askMeAbove(), token.expiresAt(), token.revokedAt() != null);
    }

    /** Only payments at the token's own shop are visible. */
    @GetMapping("/payment_intents/{id}")
    Payment get(@RequestAttribute(AGENT_TOKEN_ID) String tokenId, @PathVariable String id) {
        return view(tokenId, payments.get(tokens.find(tokenId).orElseThrow().merchantId(), id));
    }

    @PostMapping("/payment_intents/{id}/pay")
    Payment pay(@RequestAttribute(AGENT_TOKEN_ID) String tokenId, @PathVariable String id) {
        return view(tokenId, agentPayments.pay(tokenId, id));
    }

    private Payment view(String tokenId, PaymentIntent intent) {
        return new Payment(intent.id(), shop(intent.merchantId()), intent.amount(), intent.currency(),
                intent.status(), intent.lastError(), paywall.proofFor(tokenId, intent).orElse(null));
    }

    private String shop(String merchantId) {
        return merchants.name(merchantId).orElseThrow();
    }
}
