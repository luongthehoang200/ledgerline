package dev.ledgerline.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Work that should have finished already. Read from the database each time metrics are collected. */
@Component
class BacklogMetrics {
    private final JdbcClient db;

    BacklogMetrics(JdbcClient db, MeterRegistry registry) {
        this.db = db;
        gauge(registry, "ledgerline.bank.oldest.unanswered.seconds", "Age of the oldest payment or refund without an answer",
                "SELECT coalesce(extract(epoch FROM now() - min(created_at)), 0) FROM bank_operations WHERE outcome = 'PENDING'");
        gauge(registry, "ledgerline.webhooks.waiting", "Webhooks not delivered yet, including those waiting to retry",
                "SELECT count(*) FROM webhook_deliveries WHERE status = 'PENDING'");
        gauge(registry, "ledgerline.webhooks.dead", "Webhooks given up on, which need a replay",
                "SELECT count(*) FROM webhook_deliveries WHERE status = 'DEAD'");
    }

    private void gauge(MeterRegistry registry, String name, String description, String sql) {
        Gauge.builder(name, () -> db.sql(sql).query(Double.class).single())
                .description(description).register(registry);
    }
}
