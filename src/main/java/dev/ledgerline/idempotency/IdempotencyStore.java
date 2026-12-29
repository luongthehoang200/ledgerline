package dev.ledgerline.idempotency;

import java.time.Duration;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

/** All SQL for idempotency keys. */
@Repository
public class IdempotencyStore {
    private final JdbcClient db;
    private final Duration takeOverAfter;

    IdempotencyStore(JdbcClient db, @Value("${ledgerline.idempotency.take-over-after}") Duration takeOverAfter) {
        this.db = db;
        this.takeOverAfter = takeOverAfter;
    }

    /**
     * Tries to become the one request that is allowed to run for this key.
     *
     * @return true if this request won, false if the key was already taken
     */
    boolean claim(String id, String merchantId, String key, String fingerprint) {
        // Insert without checking first: simultaneous requests would all see "no key yet".
        // The primary key lets only one insert through; the others add 0 rows.
        return db.sql("""
                INSERT INTO idempotency_keys (id, merchant_id, key, fingerprint)
                VALUES (?, ?, ?, ?) ON CONFLICT (merchant_id, key) DO NOTHING""")
                .params(id, merchantId, key, fingerprint).update() == 1;
    }

    /** Takes over a request that started long ago and never finished, probably because we crashed. */
    boolean takeOver(String merchantId, String key, String fingerprint) {
        return db.sql("""
                UPDATE idempotency_keys SET started_at = now()
                WHERE merchant_id = ? AND key = ? AND fingerprint = ?
                  AND response_code IS NULL AND started_at < now() - make_interval(secs => ?)""")
                .params(merchantId, key, fingerprint, takeOverAfter.toMillis() / 1000.0).update() == 1;
    }

    Optional<SavedRequest> find(String merchantId, String key) {
        return db.sql("SELECT * FROM idempotency_keys WHERE merchant_id = ? AND key = ?")
                .params(merchantId, key)
                .query((row, n) -> new SavedRequest(row.getString("id"), row.getString("fingerprint"),
                        row.getObject("response_code", Integer.class), row.getString("response_body")))
                .optional();
    }

    /**
     * Marks this request's work as saved. Call it in the transaction that saves the
     * work, after locking the payment.
     *
     * @return false if the work was already saved, by an earlier run that crashed
     *     before it could answer. Always true without a key, when the id is null.
     */
    public boolean firstToSaveWork(String id) {
        return id == null
                || db.sql("UPDATE idempotency_keys SET work_saved = true WHERE id = ? AND NOT work_saved")
                        .param(id).update() == 1;
    }

    void finish(String id, int responseCode, String responseBody) {
        db.sql("UPDATE idempotency_keys SET response_code = ?, response_body = ? WHERE id = ? AND response_code IS NULL")
                .params(responseCode, responseBody, id).update();
    }

    @Scheduled(fixedDelayString = "PT1H")
    public void deleteExpired() {
        db.sql("DELETE FROM idempotency_keys WHERE started_at < now() - interval '24 hours'").update();
    }

    /** The response code is null while the request is still running. */
    record SavedRequest(String id, String fingerprint, Integer responseCode, String responseBody) {
        boolean finished() {
            return responseCode != null;
        }
    }
}
