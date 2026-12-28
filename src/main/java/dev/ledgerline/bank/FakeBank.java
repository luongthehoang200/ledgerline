package dev.ledgerline.bank;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * A pretend bank. The test card decides what happens:
 * <pre>
 * pm_card_ok                  approved
 * pm_card_declined            declined
 * pm_card_insufficient_funds  declined
 * pm_card_reply_lost          the bank does it, but the first reply never reaches us
 * pm_card_request_lost        the first request never reaches the bank
 * pm_card_never_answers       no request for this card ever gets an answer
 * pm_card_refund_fails        payments are approved, refunds are declined
 * </pre>
 */
@Component
public class FakeBank implements Bank {
    private final JdbcClient db;
    private final Duration maxDelay;

    public FakeBank(JdbcClient db, @Value("${ledgerline.fake-bank.max-delay}") Duration maxDelay) {
        this.db = db;
        this.maxDelay = maxDelay;
    }

    @Override
    public Answer execute(Request request) throws BankTimeoutException {
        String card = request.paymentMethod();
        think();
        if (card.equals("pm_card_never_answers")) {
            throw new BankTimeoutException();
        }
        if (card.equals("pm_card_request_lost") && firstTimeDropped(request.reference())) {
            throw new BankTimeoutException();
        }
        boolean isNew = db.sql("""
                INSERT INTO fake_bank.operations (reference, kind, amount, payment_method, decline_code)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""")
                .params(request.reference(), request.kind().name(), request.amount(), card,
                        declineCode(card, request.kind()))
                .update() == 1;
        if (card.equals("pm_card_reply_lost") && isNew) {
            throw new BankTimeoutException();
        }
        return db.sql("SELECT decline_code, processed_at FROM fake_bank.operations WHERE reference = ?")
                .param(request.reference())
                .query((row, n) -> new Answer(row.getString("decline_code"),
                        row.getTimestamp("processed_at").toInstant()))
                .single();
    }

    private boolean firstTimeDropped(String reference) {
        return db.sql("INSERT INTO fake_bank.dropped_requests VALUES (?) ON CONFLICT DO NOTHING")
                .param(reference).update() == 1;
    }

    @Override
    public List<StatementLine> statement(LocalDate day) {
        return db.sql("""
                SELECT reference, kind, amount FROM fake_bank.operations
                WHERE decline_code IS NULL AND processed_at >= ? AND processed_at < ?""")
                .params(day.atStartOfDay().atOffset(ZoneOffset.UTC), day.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC))
                .query((row, n) -> new StatementLine(row.getString("reference"),
                        BankOperationKind.valueOf(row.getString("kind")), row.getLong("amount")))
                .list();
    }

    private void think() {
        if (maxDelay.isPositive()) {
            try {
                Thread.sleep(ThreadLocalRandom.current().nextLong(maxDelay.toMillis() + 1));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static String declineCode(String card, BankOperationKind kind) {
        return switch (card) {
            case "pm_card_ok", "pm_card_reply_lost", "pm_card_request_lost" -> null;
            case "pm_card_refund_fails" -> kind == BankOperationKind.REFUND ? "refund_not_possible" : null;
            case "pm_card_insufficient_funds" -> "insufficient_funds";
            case "pm_card_declined" -> "card_declined";
            default -> "unknown_card";
        };
    }
}
