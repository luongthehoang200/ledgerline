package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "management.prometheus.metrics.export.enabled=true") // off in tests by default
class MetricsTest extends ApiTest {
    @Value("${local.management.port}") int managementPort;

    @Test
    void showsBankCallsAndStuckPayments() throws Exception {
        paid(5000);
        confirm(create(5000), "pm_card_declined");
        confirm(create(5000), "pm_card_reply_lost");
        db.sql("UPDATE bank_operations SET created_at = now() - interval '90 seconds' WHERE outcome = 'PENDING'").update();

        assertThat(value("ledgerline_bank_calls_seconds_count{kind=\"sale\",result=\"approved\"}")).isPositive();
        assertThat(value("ledgerline_bank_calls_seconds_count{kind=\"sale\",result=\"declined\"}")).isPositive();
        assertThat(value("ledgerline_bank_calls_seconds_count{kind=\"sale\",result=\"no_answer\"}")).isPositive();
        assertThat(value("ledgerline_bank_oldest_unanswered_seconds")).isGreaterThanOrEqualTo(90);
        assertThat(value("ledgerline_webhooks_waiting")).isNotNegative();
        assertThat(value("ledgerline_webhooks_dead")).isNotNegative();
    }

    @Test
    void metricsAreNotOnThePublicPort() throws Exception {
        assertThat(fetch(port, "/actuator/prometheus").statusCode()).isEqualTo(404);
        assertThat(fetch(managementPort, "/actuator/health").statusCode()).isEqualTo(200);
        assertThat(fetch(managementPort, "/actuator/env").statusCode()).isEqualTo(404);
    }

    private double value(String name) throws Exception {
        return fetch(managementPort, "/actuator/prometheus").body().lines()
                .filter(line -> line.startsWith(name + " "))
                .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' '))))
                .findFirst().orElseThrow(() -> new AssertionError("no metric " + name));
    }

    private HttpResponse<String> fetch(int port, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                BodyHandlers.ofString());
    }
}
