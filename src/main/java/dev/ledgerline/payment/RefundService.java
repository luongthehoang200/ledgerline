package dev.ledgerline.payment;

import dev.ledgerline.Ids;
import dev.ledgerline.api.ApiException;
import dev.ledgerline.bank.Bank;
import dev.ledgerline.bank.BankOperationKind;
import dev.ledgerline.ledger.Ledger;
import dev.ledgerline.webhook.Webhooks;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Sends money back, in full or in parts, using the same three steps as {@link PaymentService}. */
@Service
public class RefundService {
    private final JdbcClient db;
    private final PaymentService payments;
    private final BankOperations operations;
    private final Ledger ledger;
    private final Webhooks webhooks;
    private final TransactionTemplate tx;

    RefundService(JdbcClient db, PaymentService payments, BankOperations operations, Ledger ledger,
            Webhooks webhooks, TransactionTemplate tx) {
        this.db = db;
        this.payments = payments;
        this.operations = operations;
        this.ledger = ledger;
        this.webhooks = webhooks;
        this.tx = tx;
    }

    /** A null amount refunds whatever is left. */
    public Refund create(String merchantId, String intentId, Long requestedAmount, String requestId) {
        Optional<Refund> alreadyCreated = findByRequest(requestId);
        if (alreadyCreated.isPresent()) {
            return alreadyCreated.get(); // this request crashed earlier and is running again
        }
        PendingOperation operation = tx.execute(status -> {
            payments.get(merchantId, intentId);
            // The lock makes simultaneous refunds take turns, so each sees the ones before it.
            PaymentIntent intent = payments.lock(intentId);
            if (intent.status() != BankOperationKind.REFUND.from) {
                throw ApiException.wrongStatus(BankOperationKind.REFUND, intent.status());
            }
            long left = intent.amount() - refundedOrInProgress(intentId);
            long amount = requestedAmount == null ? left : requestedAmount;
            if (amount > left || left == 0) {
                throw ApiException.refundTooLarge(left);
            }
            String id = Ids.next("re");
            db.sql("INSERT INTO refunds (id, intent_id, amount, created_by_request) VALUES (?, ?, ?, ?)")
                    .params(id, intentId, amount, requestId).update();
            return operations.save(intent, BankOperationKind.REFUND, amount, intent.paymentMethod(), id);
        });
        finish(operation);
        return find(operation.refundId());
    }

    void finish(PendingOperation operation) {
        operations.askBank(operation, answer -> settle(operation, answer));
    }

    private void settle(PendingOperation operation, Bank.Answer answer) {
        tx.executeWithoutResult(status -> {
            if (!operations.settle(operation, answer)) {
                return;
            }
            db.sql("UPDATE refunds SET status = ? WHERE id = ?")
                    .params(answer.approved() ? "SUCCEEDED" : "FAILED", operation.refundId()).update();
            PaymentIntent intent = payments.get(operation.intentId());
            Refund refund = find(operation.refundId());
            if (answer.approved()) {
                ledger.recordRefund(intent, refund.amount());
            }
            webhooks.emit(intent.merchantId(), answer.approved() ? "refund.succeeded" : "refund.failed", refund);
        });
    }

    private long refundedOrInProgress(String intentId) {
        return db.sql("SELECT coalesce(sum(amount), 0) FROM refunds WHERE intent_id = ? AND status <> 'FAILED'")
                .param(intentId).query(Long.class).single();
    }

    private Refund find(String id) {
        return db.sql("SELECT * FROM refunds WHERE id = ?").param(id).query(RefundService::refund).single();
    }

    private Optional<Refund> findByRequest(String requestId) {
        return db.sql("SELECT * FROM refunds WHERE created_by_request = ?")
                .param(requestId).query(RefundService::refund).optional();
    }

    private static Refund refund(ResultSet row, int n) throws SQLException {
        return new Refund(row.getString("id"), row.getString("intent_id"), row.getLong("amount"),
                Refund.Status.valueOf(row.getString("status")), row.getTimestamp("created_at").toInstant());
    }
}
