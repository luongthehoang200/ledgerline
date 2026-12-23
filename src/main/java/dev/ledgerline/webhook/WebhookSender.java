package dev.ledgerline.webhook;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends saved events. Taking a delivery also schedules its next attempt, so if
 * we crash while sending, it is simply tried again. The price is that a shop
 * can receive the same event twice, and must ignore event ids it has seen.
 */
@Component
public class WebhookSender {
    static final int MAX_ATTEMPTS = 8;
    private static final int BATCH = 50;
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final JdbcClient db;
    private final WebhookUrls urls;
    private final String backoffSeconds;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER) // a redirect could point into our own network
            .build();

    WebhookSender(JdbcClient db, WebhookUrls urls, @Value("${ledgerline.webhooks.backoff}") Duration[] backoff) {
        if (backoff.length != MAX_ATTEMPTS - 1) {
            throw new IllegalArgumentException("ledgerline.webhooks.backoff needs " + (MAX_ATTEMPTS - 1) + " waits");
        }
        this.db = db;
        this.urls = urls;
        this.backoffSeconds = Arrays.stream(backoff).map(wait -> String.valueOf(wait.toMillis() / 1000.0))
                .collect(Collectors.joining(",", "{", "}"));
    }

    private record Delivery(String id, int attempts, String url, String secret, String payload) {}

    @Scheduled(fixedDelayString = "${ledgerline.webhooks.interval}",
            initialDelayString = "${ledgerline.webhooks.interval}")
    public void sendDue() {
        List<Delivery> batch;
        do {
            batch = takeDue();
            try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
                batch.forEach(delivery -> threads.submit(() -> send(delivery)));
            }
        } while (batch.size() == BATCH);
    }

    /** SKIP LOCKED lets several copies of the app share the work without sending the same one. */
    private List<Delivery> takeDue() {
        return db.sql("""
                UPDATE webhook_deliveries d
                SET attempts = d.attempts + 1,
                    next_attempt_at = now() + make_interval(secs => (?::float8[])[least(d.attempts + 1, ?)])
                FROM webhook_endpoints w, events e
                WHERE w.id = d.endpoint_id AND e.id = d.event_id AND d.id IN (
                    SELECT id FROM webhook_deliveries WHERE status = 'PENDING' AND next_attempt_at <= now()
                    ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING d.id, d.attempts, w.url, w.secret, e.payload""")
                .params(backoffSeconds, MAX_ATTEMPTS - 1, BATCH)
                .query(Delivery.class).list();
    }

    private void send(Delivery delivery) {
        String result;
        boolean delivered = false;
        try {
            urls.check(delivery.url()); // again, because its DNS may have changed since it was registered
            var request = HttpRequest.newBuilder(URI.create(delivery.url()))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header(WebhookSignature.HEADER,
                            WebhookSignature.sign(delivery.secret(), Instant.now(), delivery.payload()))
                    .POST(BodyPublishers.ofString(delivery.payload()))
                    .build();
            int code = http.send(request, BodyHandlers.discarding()).statusCode();
            delivered = code >= 200 && code < 300;
            result = "HTTP " + code;
        } catch (IOException | RuntimeException e) {
            result = e.getClass().getSimpleName();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return; // shutting down; the next attempt is already scheduled
        }
        String status = delivered ? "DELIVERED" : delivery.attempts() >= MAX_ATTEMPTS ? "DEAD" : "PENDING";
        db.sql("UPDATE webhook_deliveries SET status = ?, last_result = ? WHERE id = ? AND status = 'PENDING'")
                .params(status, result, delivery.id()).update();
    }
}
