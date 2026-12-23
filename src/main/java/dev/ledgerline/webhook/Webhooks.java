package dev.ledgerline.webhook;

import dev.ledgerline.Ids;
import dev.ledgerline.api.ApiException;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Tells shops what happened. Events are saved here and sent later by {@link WebhookSender}. */
@Service
public class Webhooks {
    private final JdbcClient db;
    private final JsonMapper json;
    private final WebhookUrls urls;

    Webhooks(JdbcClient db, JsonMapper json, WebhookUrls urls) {
        this.db = db;
        this.json = json;
        this.urls = urls;
    }

    record Event(String id, String type, Instant createdAt, Object data) {}

    public record Endpoint(String id, String url, String secret) {}

    public record EventSummary(String id, String type, Instant createdAt, String delivery, int attempts,
            String lastResult) {}

    /**
     * Saves the event in the caller's transaction (the "outbox"). If the payment
     * is saved, so is its event; if it rolls back, the event disappears too.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void emit(String merchantId, String type, Object data) {
        String id = Ids.next("evt");
        String payload = json.writeValueAsString(new Event(id, type, Instant.now(), data));
        db.sql("INSERT INTO events (id, merchant_id, type, payload) VALUES (?, ?, ?, ?)")
                .params(id, merchantId, type, payload).update();
        db.sql("""
                INSERT INTO webhook_deliveries (id, event_id, endpoint_id)
                SELECT 'del_' || gen_random_uuid(), ?, id FROM webhook_endpoints WHERE merchant_id = ?""")
                .params(id, merchantId).update();
    }

    /** The secret is only returned here, so the shop can check our signatures. */
    public Endpoint register(String merchantId, String url) {
        urls.check(url);
        var endpoint = new Endpoint(Ids.next("we"), url, Ids.next("whsec") + Ids.next(""));
        db.sql("INSERT INTO webhook_endpoints (id, merchant_id, url, secret) VALUES (?, ?, ?, ?)")
                .params(endpoint.id(), merchantId, url, endpoint.secret()).update();
        return endpoint;
    }

    /** One line per event and endpoint. Delivery is null if the shop had no endpoint at the time. */
    public List<EventSummary> latest(String merchantId) {
        return db.sql("""
                SELECT e.id, e.type, e.created_at, d.status AS delivery,
                       coalesce(d.attempts, 0) AS attempts, d.last_result
                FROM events e LEFT JOIN webhook_deliveries d ON d.event_id = e.id
                WHERE e.merchant_id = ? ORDER BY e.created_at DESC LIMIT 50""")
                .param(merchantId)
                .query((row, n) -> new EventSummary(row.getString("id"), row.getString("type"),
                        row.getTimestamp("created_at").toInstant(), row.getString("delivery"),
                        row.getInt("attempts"), row.getString("last_result")))
                .list();
    }

    /** Sends an event again from the start, whether it was delivered or given up on. */
    public void replay(String merchantId, String eventId) {
        int queued = db.sql("""
                UPDATE webhook_deliveries d SET status = 'PENDING', attempts = 0, next_attempt_at = now()
                FROM events e WHERE e.id = d.event_id AND e.id = ? AND e.merchant_id = ?""")
                .params(eventId, merchantId).update();
        if (queued == 0) {
            throw ApiException.notFound(eventId);
        }
    }
}
