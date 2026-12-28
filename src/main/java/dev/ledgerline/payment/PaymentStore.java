package dev.ledgerline.payment;

import dev.ledgerline.payment.PaymentIntent.CaptureMethod;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL for payments. */
@Repository
class PaymentStore {
    private final JdbcClient db;

    PaymentStore(JdbcClient db) {
        this.db = db;
    }

    /** False if the given request already created a payment. */
    boolean insert(String id, String merchantId, long amount, String currency, CaptureMethod captureMethod,
            String requestId) {
        return db.sql("""
                INSERT INTO payment_intents
                    (id, merchant_id, amount, currency, capture_method, created_by_request, status)
                VALUES (?, ?, ?, ?, ?, ?, 'REQUIRES_PAYMENT_METHOD')
                ON CONFLICT (created_by_request) DO NOTHING""")
                .params(id, merchantId, amount, currency, captureMethod.name(), requestId)
                .update() == 1;
    }

    Optional<PaymentIntent> findByRequest(String requestId) {
        return db.sql("SELECT * FROM payment_intents WHERE created_by_request = ?")
                .param(requestId).query(PaymentStore::intent).optional();
    }

    Optional<PaymentIntent> find(String id) {
        return db.sql("SELECT * FROM payment_intents WHERE id = ?")
                .param(id).query(PaymentStore::intent).optional();
    }

    /** Reads the payment and makes other requests for it wait until this transaction ends. */
    Optional<PaymentIntent> findAndLock(String id) {
        return db.sql("SELECT * FROM payment_intents WHERE id = ? FOR UPDATE")
                .param(id).query(PaymentStore::intent).optional();
    }

    /** Newest first. Starts after the given payment, or at the newest if that is null. */
    List<PaymentIntent> page(String merchantId, String startingAfter, int limit) {
        return db.sql("""
                SELECT * FROM payment_intents
                WHERE merchant_id = :merchant AND (:after::text IS NULL OR (created_at, id) <
                    (SELECT created_at, id FROM payment_intents WHERE id = :after))
                ORDER BY created_at DESC, id DESC LIMIT :limit""")
                .param("merchant", merchantId).param("after", startingAfter, Types.VARCHAR).param("limit", limit)
                .query(PaymentStore::intent).list();
    }

    void update(String id, PaymentStatus status, String paymentMethod, String lastError, String agentTokenId) {
        db.sql("""
                UPDATE payment_intents SET status = ?, payment_method = ?, last_error = ?, agent_token_id = ?
                WHERE id = ?""")
                .params(status.name(), paymentMethod, lastError, agentTokenId, id).update();
    }

    private static PaymentIntent intent(ResultSet row, int n) throws SQLException {
        return new PaymentIntent(
                row.getString("id"), row.getString("merchant_id"), row.getLong("amount"), row.getString("currency"),
                CaptureMethod.valueOf(row.getString("capture_method")),
                PaymentStatus.valueOf(row.getString("status")),
                row.getString("payment_method"), row.getString("last_error"), row.getString("agent_token_id"),
                row.getTimestamp("created_at").toInstant());
    }
}
