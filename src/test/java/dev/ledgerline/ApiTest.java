package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.merchant.Merchants;
import dev.ledgerline.payment.PendingOperationResolver;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Shared setup: drives the real HTTP API against a real PostgreSQL. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "ledgerline.demo=true",
            "ledgerline.webhooks.allow-private=true",
            "management.server.port=0",
            // Tests trigger background work themselves.
            "ledgerline.resolver.interval=1h",
            "ledgerline.webhooks.interval=1h"})
@Import(LocalPostgres.class)
abstract class ApiTest {
    @Value("${local.server.port}") int port;
    @Autowired Merchants merchants;
    @Autowired PendingOperationResolver resolver;
    @Autowired JdbcClient db;

    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = new JsonMapper();
    String key;
    String merchantId;

    record Reply(int code, JsonNode body) {
        String status() { return body.path("status").asString(); }
        String error() { return body.path("error").path("code").asString(); }
    }

    @BeforeEach
    void newShop() {
        key = Ids.next("sk_test");
        merchantId = merchants.create("Ben's Books", key);
    }

    /** Holds after every test in every class. */
    @AfterEach
    void ledgerTotalsZero() {
        assertThat(db.sql("SELECT coalesce(sum(amount), 0) FROM ledger_entries").query(Long.class).single()).isZero();
    }

    String paid(long amount) throws Exception {
        String id = create(amount);
        assertThat(confirm(id, "pm_card_ok").status()).isEqualTo("SUCCEEDED");
        return id;
    }

    String create(long amount) throws Exception {
        return post("", "{\"amount\": " + amount + ", \"currency\": \"usd\"}").body().path("id").asString();
    }

    String create(String captureMethod) throws Exception {
        return post("", "{\"amount\": 5000, \"currency\": \"usd\", \"capture_method\": \"" + captureMethod + "\"}")
                .body().path("id").asString();
    }

    Reply confirm(String id, String card) throws Exception {
        return post("/" + id + "/confirm", "{\"payment_method\": \"" + card + "\"}");
    }

    /** Takes a payment id or a full path. */
    Reply get(String idOrPath) throws Exception {
        return send(request(idOrPath.startsWith("/") ? idOrPath : "/" + idOrPath).GET());
    }

    Reply post(String path, String body) throws Exception {
        return send(request(path).header("Content-Type", "application/json").POST(BodyPublishers.ofString(body)));
    }

    Reply postWithKey(String idempotencyKey, String path, String body) throws Exception {
        return send(request(path).header("Content-Type", "application/json")
                .header("Idempotency-Key", idempotencyKey).POST(BodyPublishers.ofString(body)));
    }

    /** Runs the same call from many threads, released at the same moment. */
    List<Reply> allAtOnce(int callers, Callable<Reply> call) throws Exception {
        var start = new CountDownLatch(1);
        List<Reply> replies = new ArrayList<>();
        try (var threads = Executors.newFixedThreadPool(callers)) {
            List<Future<Reply>> pending = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                pending.add(threads.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            for (Future<Reply> reply : pending) {
                replies.add(reply.get());
            }
        }
        return replies;
    }

    /** Paths that are empty or start with a payment id are short for /v1/payment_intents. */
    HttpRequest.Builder request(String path) {
        boolean isPaymentPath = path.isEmpty() || path.startsWith("/pi_");
        String fullPath = isPaymentPath ? "/v1/payment_intents" + path : path;
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + fullPath))
                .header("Authorization", "Bearer " + key);
    }

    Reply send(HttpRequest.Builder request) throws Exception {
        var response = http.send(request.build(), BodyHandlers.ofString());
        String body = response.body().isEmpty() ? "{}" : response.body();
        return new Reply(response.statusCode(), json.readTree(body));
    }

    /** What the bank itself says happened, not what we believe happened. */
    List<String> bankOperations(String intentId) {
        return db.sql("""
                SELECT b.kind FROM fake_bank.operations b
                JOIN bank_operations o ON o.id = b.reference WHERE o.intent_id = ?""")
                .param(intentId).query(String.class).list();
    }
}
