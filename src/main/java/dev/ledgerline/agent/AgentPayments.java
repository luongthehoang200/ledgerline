package dev.ledgerline.agent;

import dev.ledgerline.api.ApiException;
import dev.ledgerline.bank.BankOperationKind;
import dev.ledgerline.payment.PaymentIntent;
import dev.ledgerline.payment.PaymentService;
import dev.ledgerline.payment.PaymentStatus;
import dev.ledgerline.payment.PendingOperation;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Lets an AI agent pay with its owner's card, within limits.
 *
 * <p>We assume the agent can be tricked into asking for anything. So nothing
 * here trusts the agent: the limits come from the token, the amount and shop
 * come from the payment, and only the owner can approve or change anything.
 */
@Service
public class AgentPayments {
    private final AgentTokens tokens;
    private final PaymentService payments;
    private final TransactionTemplate tx;

    AgentPayments(AgentTokens tokens, PaymentService payments, TransactionTemplate tx) {
        this.tokens = tokens;
        this.payments = payments;
        this.tx = tx;
    }

    /** Refusal is null unless refused. Charge is null if refused or waiting for approval. */
    private record Decision(String refusal, PendingOperation charge) {}

    /** The agent asks to pay. Returns a REQUIRES_ACTION payment if the owner must approve it. */
    public PaymentIntent pay(String tokenId, String intentId) {
        return carryOut(intentId, tx.execute(status -> decide(tokenId, payments.lock(intentId), false)));
    }

    /** The owner says yes. Every limit is checked again, since time has passed. */
    public PaymentIntent approve(String walletId, String intentId) {
        return carryOut(intentId, tx.execute(status -> {
            PaymentIntent waiting = lockWaiting(walletId, intentId);
            return decide(waiting.agentTokenId(), payments.stopWaiting(waiting), true);
        }));
    }

    /** The owner says no. The shop can still be paid some other way. */
    public PaymentIntent deny(String walletId, String intentId) {
        return tx.execute(status -> {
            PaymentIntent waiting = lockWaiting(walletId, intentId);
            tokens.log(waiting.agentTokenId(), intentId, "DENIED_BY_OWNER");
            return payments.stopWaiting(waiting);
        });
    }

    /** Never throws for a refusal, because that would also undo the log entry. */
    private Decision decide(String tokenId, PaymentIntent intent, boolean approved) {
        if (intent.status() != PaymentStatus.REQUIRES_PAYMENT_METHOD) {
            throw ApiException.wrongStatus(BankOperationKind.SALE, intent.status());
        }
        AgentToken token = tokens.find(tokenId).orElseThrow();
        String refusal = refusal(token, intent);
        if (refusal == null && !approved && token.askMeAbove() != null && intent.amount() > token.askMeAbove()) {
            payments.waitForApproval(intent, tokenId);
            tokens.log(tokenId, intent.id(), "WAITING_FOR_OWNER");
            return new Decision(null, null);
        }
        // refusal() gives a clear reason; spend() is what actually enforces the limits.
        if (refusal == null && !tokens.spend(tokenId, intent.merchantId(), intent.currency(), intent.amount())) {
            refusal = "OVER_LIMIT";
        }
        if (refusal != null) {
            tokens.log(tokenId, intent.id(), "REFUSED_" + refusal);
            return new Decision(refusal, null);
        }
        tokens.log(tokenId, intent.id(), approved ? "ALLOWED_BY_OWNER" : "ALLOWED");
        return new Decision(null, payments.beginCharge(intent, tokens.cardOf(token.walletId()), tokenId));
    }

    private static String refusal(AgentToken token, PaymentIntent intent) {
        if (token.revokedAt() != null) {
            return "REVOKED";
        }
        if (!token.expiresAt().isAfter(Instant.now())) {
            return "EXPIRED";
        }
        if (!token.merchantId().equals(intent.merchantId())) {
            return "WRONG_SHOP";
        }
        if (!token.currency().equals(intent.currency())) {
            return "WRONG_CURRENCY";
        }
        return intent.amount() > token.left() ? "OVER_LIMIT" : null;
    }

    private PaymentIntent carryOut(String intentId, Decision decision) {
        if (decision.refusal() != null) {
            throw ApiException.agentRefused(decision.refusal());
        }
        return decision.charge() == null ? payments.get(intentId) : payments.finish(decision.charge());
    }

    private PaymentIntent lockWaiting(String walletId, String intentId) {
        PaymentIntent intent = payments.lock(intentId);
        boolean theirs = intent.status() == PaymentStatus.REQUIRES_ACTION
                && tokens.find(intent.agentTokenId()).orElseThrow().walletId().equals(walletId);
        if (!theirs) {
            throw ApiException.notFound(intentId);
        }
        return intent;
    }
}
