package dev.ledgerline.payment;

import dev.ledgerline.Ids;
import dev.ledgerline.bank.Bank;
import dev.ledgerline.bank.Bank.BankTimeoutException;
import dev.ledgerline.bank.BankOperationKind;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Everything we ask the bank to do. An operation is saved before the bank is
 * called, so if no answer comes we can ask again with the same reference.
 */
@Repository
class BankOperations {
    private static final Logger log = LoggerFactory.getLogger(BankOperations.class);
    private static final Duration MAX_WAIT = Duration.ofHours(1);

    private final JdbcClient db;
    private final Bank bank;
    private final Duration retryAfter;

    BankOperations(JdbcClient db, Bank bank, @Value("${ledgerline.resolver.retry-after}") Duration retryAfter) {
        this.db = db;
        this.bank = bank;
        this.retryAfter = retryAfter;
    }

    /** The refund id is null unless this operation is a refund. */
    PendingOperation save(PaymentIntent intent, BankOperationKind kind, long amount, String paymentMethod,
            String refundId) {
        String id = Ids.next("op");
        db.sql("INSERT INTO bank_operations (id, intent_id, kind, amount, refund_id) VALUES (?, ?, ?, ?, ?)")
                .params(id, intent.id(), kind.name(), amount, refundId).update();
        return new PendingOperation(intent.id(), refundId,
                new Bank.Request(id, kind, amount, intent.currency(), paymentMethod));
    }

    /** Must be called with no transaction open, so a slow bank cannot tie up the database. */
    void askBank(PendingOperation operation, Consumer<Bank.Answer> whenAnswered) {
        Bank.Answer answer;
        Timer.Sample time = Timer.start();
        try {
            answer = bank.execute(operation.request());
            time.stop(bankCalls(operation, answer.approved() ? "approved" : "declined"));
        } catch (BankTimeoutException e) {
            time.stop(bankCalls(operation, "no_answer"));
            // Not a failure: the money may have moved. The operation stays PENDING until we know.
            log.info("No answer from the bank for {}", operation.request().reference());
            return;
        }
        whenAnswered.accept(answer);
    }

    private Timer bankCalls(PendingOperation operation, String result) {
        return Metrics.timer("ledgerline.bank.calls",
                "kind", operation.request().kind().name().toLowerCase(Locale.ROOT), "result", result);
    }

    /** True only for the first caller, so one answer is never applied twice. */
    boolean settle(PendingOperation operation, Bank.Answer answer) {
        return db.sql("""
                UPDATE bank_operations SET outcome = ?, bank_processed_at = ?, settled_at = now()
                WHERE id = ? AND outcome = 'PENDING'""")
                .params(answer.approved() ? "APPROVED" : "DECLINED", answer.processedAt().atOffset(ZoneOffset.UTC),
                        operation.request().reference())
                .update() == 1;
    }

    /**
     * Takes unanswered operations that are due, and schedules the next retry of
     * each: 10 seconds later, then 20, 40 and so on, up to an hour. Old stuck ones
     * therefore step aside for newer ones, and SKIP LOCKED stops several copies of
     * the app from asking about the same one.
     */
    List<PendingOperation> takeDue(Duration minAge, int limit) {
        return db.sql("""
                WITH due AS MATERIALIZED (
                    SELECT id FROM bank_operations
                    WHERE outcome = 'PENDING' AND next_retry_at <= now()
                      AND created_at <= now() - make_interval(secs => ?)
                    ORDER BY next_retry_at LIMIT ? FOR UPDATE SKIP LOCKED)
                UPDATE bank_operations o
                SET retries = o.retries + 1,
                    next_retry_at = now() + make_interval(secs => least(?, ? * 2 ^ least(o.retries, 20)))
                FROM due, payment_intents i
                WHERE o.id = due.id AND i.id = o.intent_id
                RETURNING o.*, i.currency, i.payment_method""")
                .params(minAge.toMillis() / 1000.0, limit, MAX_WAIT.toSeconds(), retryAfter.toMillis() / 1000.0)
                .query((row, n) -> new PendingOperation(row.getString("intent_id"), row.getString("refund_id"),
                        new Bank.Request(row.getString("id"), BankOperationKind.valueOf(row.getString("kind")),
                                row.getLong("amount"), row.getString("currency"), row.getString("payment_method"))))
                .list();
    }
}
