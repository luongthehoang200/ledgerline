package dev.ledgerline.ledger;

import dev.ledgerline.Ids;
import dev.ledgerline.payment.PaymentIntent;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The record of where money went. Each movement is a set of entries that total
 * zero, and the database refuses any that do not. Nothing is ever edited.
 */
@Repository
@Transactional(propagation = Propagation.MANDATORY) // entries must commit together with the status they explain
public class Ledger {
    private static final String BANK = "bank";
    private static final String FEES = "fees";

    private final JdbcClient db;

    Ledger(JdbcClient db) {
        this.db = db;
    }

    public void recordPayment(PaymentIntent intent) {
        long fee = Fees.on(intent.amount());
        record("PAYMENT", intent.id(), Map.of(
                BANK, -intent.amount(),
                merchant(intent.merchantId()), intent.amount() - fee,
                FEES, fee));
    }

    /** We keep the fee, so the shop pays back the full refund amount. */
    public void recordRefund(PaymentIntent intent, long amount) {
        record("REFUND", intent.id(), Map.of(
                BANK, amount,
                merchant(intent.merchantId()), -amount));
    }

    @Transactional(propagation = Propagation.SUPPORTS)
    public long balance(String merchantId) {
        return total(merchant(merchantId));
    }

    /** What the bank should have collected for us, after refunds. */
    @Transactional(propagation = Propagation.SUPPORTS)
    public long collectedByBank() {
        return -total(BANK);
    }

    private long total(String account) {
        return db.sql("SELECT coalesce(sum(amount), 0) FROM ledger_entries WHERE account = ?")
                .param(account).query(Long.class).single();
    }

    private void record(String kind, String intentId, Map<String, Long> entries) {
        String id = Ids.next("ltx");
        db.sql("INSERT INTO ledger_transactions (id, kind, intent_id) VALUES (?, ?, ?)")
                .params(id, kind, intentId).update();
        entries.forEach((account, amount) ->
                db.sql("INSERT INTO ledger_entries (transaction_id, account, amount) VALUES (?, ?, ?)")
                        .params(id, account, amount).update());
    }

    private static String merchant(String id) {
        return "merchant:" + id;
    }
}
