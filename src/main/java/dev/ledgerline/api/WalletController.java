package dev.ledgerline.api;

import static dev.ledgerline.api.ApiKeyInterceptor.WALLET_ID;

import dev.ledgerline.Ids;
import dev.ledgerline.agent.AgentPayments;
import dev.ledgerline.agent.AgentToken;
import dev.ledgerline.agent.AgentTokens;
import dev.ledgerline.merchant.Merchants;
import dev.ledgerline.payment.PaymentStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** For the person who owns the card: give agents limited tokens, watch them, approve or stop them. */
@RestController
@RequestMapping("/wallet/v1")
class WalletController {
    private final AgentTokens tokens;
    private final AgentPayments agentPayments;
    private final Merchants merchants;

    WalletController(AgentTokens tokens, AgentPayments agentPayments, Merchants merchants) {
        this.tokens = tokens;
        this.agentPayments = agentPayments;
        this.merchants = merchants;
    }

    /** Leave out ask_me_above to let the agent spend up to the limit without asking. */
    record TokenRequest(
            @NotBlank String merchantId,
            @NotNull @Min(1) @Max(99_999_999) Long maxAmount,
            @NotNull @Pattern(regexp = "usd", message = "must be usd") String currency,
            @NotNull @Future Instant expiresAt,
            @Min(0) Long askMeAbove) {}

    /** The secret is only shown here. */
    record NewToken(String secret, AgentToken token) {}

    record Outcome(String paymentIntent, PaymentStatus status) {}

    @PostMapping("/agent_tokens")
    @ResponseStatus(HttpStatus.CREATED)
    NewToken create(@RequestAttribute(WALLET_ID) String walletId, @Valid @RequestBody TokenRequest body) {
        if (merchants.name(body.merchantId()).isEmpty()) {
            throw ApiException.notFound(body.merchantId());
        }
        String secret = Ids.next("agt_secret") + Ids.next("");
        return new NewToken(secret, tokens.create(walletId, body.merchantId(), secret, body.currency(),
                body.maxAmount(), body.askMeAbove(), body.expiresAt()));
    }

    @GetMapping("/agent_tokens")
    List<AgentToken> list(@RequestAttribute(WALLET_ID) String walletId) {
        return tokens.ofWallet(walletId);
    }

    @PostMapping("/agent_tokens/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@RequestAttribute(WALLET_ID) String walletId, @PathVariable String id) {
        if (!tokens.revoke(walletId, id)) {
            throw ApiException.notFound(id);
        }
    }

    /** Everything this person's agents tried, and what we decided. */
    @GetMapping("/agent_attempts")
    List<AgentTokens.Attempt> attempts(@RequestAttribute(WALLET_ID) String walletId) {
        return tokens.attempts(walletId);
    }

    @PostMapping("/payment_intents/{id}/approve")
    Outcome approve(@RequestAttribute(WALLET_ID) String walletId, @PathVariable String id) {
        return new Outcome(id, agentPayments.approve(walletId, id).status());
    }

    @PostMapping("/payment_intents/{id}/deny")
    Outcome deny(@RequestAttribute(WALLET_ID) String walletId, @PathVariable String id) {
        return new Outcome(id, agentPayments.deny(walletId, id).status());
    }
}
