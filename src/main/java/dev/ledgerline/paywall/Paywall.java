package dev.ledgerline.paywall;

import dev.ledgerline.Ids;
import dev.ledgerline.payment.PaymentIntent;
import dev.ledgerline.payment.PaymentIntent.CaptureMethod;
import dev.ledgerline.payment.PaymentService;
import dev.ledgerline.payment.PaymentStatus;
import java.time.Duration;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Sells access to one resource, one request at a time. The seller answers "402
 * Payment Required" with a payment; whoever pays it gets a proof that opens the
 * resource once.
 */
@Service
public class Paywall {
    private static final Duration VALID_FOR = Duration.ofMinutes(10);

    private final JdbcClient db;
    private final PaymentService payments;

    Paywall(JdbcClient db, PaymentService payments) {
        this.db = db;
        this.payments = payments;
    }

    public PaymentIntent charge(String merchantId, String resource, long amount) {
        PaymentIntent intent = payments.create(merchantId, amount, "usd", CaptureMethod.AUTOMATIC, null);
        db.sql("""
                INSERT INTO paid_access (intent_id, resource, proof) VALUES (?, ?, ?)""")
                .params(intent.id(), resource, Ids.next("proof")).update();
        return intent;
    }

    /** Only the agent that paid may see the proof. Empty for ordinary payments. */
    public Optional<String> proofFor(String agentTokenId, PaymentIntent intent) {
        if (intent.status() != PaymentStatus.SUCCEEDED || !agentTokenId.equals(intent.agentTokenId())) {
            return Optional.empty();
        }
        return db.sql("SELECT proof FROM paid_access WHERE intent_id = ?")
                .param(intent.id()).query(String.class).optional();
    }

    /**
     * One statement checks and uses up the proof, so it cannot be used twice at once.
     * Its time runs from the payment, because the owner may take a while to approve.
     */
    public boolean redeem(String resource, String proof) {
        return db.sql("""
                UPDATE paid_access a SET used_at = now() FROM bank_operations o
                WHERE o.intent_id = a.intent_id AND o.kind = 'SALE' AND o.outcome = 'APPROVED'
                  AND o.settled_at > now() - make_interval(secs => ?)
                  AND a.proof = ? AND a.resource = ? AND a.used_at IS NULL""")
                .params(VALID_FOR.toSeconds(), proof, resource).update() == 1;
    }
}
