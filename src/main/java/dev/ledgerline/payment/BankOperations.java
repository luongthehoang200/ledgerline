package dev.ledgerline.payment;

import dev.ledgerline.Ids;
import dev.ledgerline.bank.Bank;
import dev.ledgerline.bank.Bank.BankTimeoutException;
import dev.ledgerline.bank.BankOperationKind;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Everything we ask the bank to do. An operation is saved before the bank is
 * called, so if no answer comes we can ask again with the same reference.
 */
@Repository
class BankOperations {
    private static final Logger log = LoggerFactory.getLogger(BankOperations.class);

    private final JdbcClient db;
    private final Bank bank;

    BankOperations(JdbcClient db, Bank bank) {
        this.db = db;
        this.bank = bank;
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
        try {
            answer = bank.execute(operation.request());
        } catch (BankTimeoutException e) {
            // Not a failure: the money may have moved. The operation stays PENDING until we know.
            log.info("No answer from the bank for {}", operation.request().reference());
            return;
        }
        whenAnswered.accept(answer);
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

    List<PendingOperation> pending(Duration minAge) {
        return db.sql("""
                SELECT o.*, i.currency, i.payment_method
                FROM bank_operations o JOIN payment_intents i ON i.id = o.intent_id
                WHERE o.outcome = 'PENDING' AND o.created_at <= now() - make_interval(secs => ?)
                ORDER BY o.created_at LIMIT 100""")
                .param(minAge.toMillis() / 1000.0)
                .query((row, n) -> new PendingOperation(row.getString("intent_id"), row.getString("refund_id"),
                        new Bank.Request(row.getString("id"), BankOperationKind.valueOf(row.getString("kind")),
                                row.getLong("amount"), row.getString("currency"), row.getString("payment_method"))))
                .list();
    }
}
