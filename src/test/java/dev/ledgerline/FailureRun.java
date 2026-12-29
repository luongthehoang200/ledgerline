package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import dev.ledgerline.webhook.WebhookSignature;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * `make failure-test`: runs the app as a separate process, sends it thousands of
 * payments, and kills it several times while they are in progress. Then it
 * checks, directly in the database, that no money was lost or taken twice.
 */
class FailureRun {
    private static final int ORDERS = 3000;
    private static final int CUSTOMERS_AT_ONCE = 32;
    private static final int KILLS = 3;
    private static final int AGENTS = 40;
    private static final int PURCHASES_PER_AGENT = 10;
    private static final long AGENT_LIMIT = 5000;
    private static final long AGENT_PURCHASE = 1000; // so each agent tries to spend twice its limit

    private static final String SHOP_KEY = "sk_failure_test";
    private static final String WEBHOOK_SECRET = "whsec_failure_test";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final JsonMapper json = new JsonMapper();
    private final AtomicInteger finishedOrders = new AtomicInteger();
    private final AtomicInteger duplicatesSent = new AtomicInteger();
    private final AtomicInteger connectionErrors = new AtomicInteger();
    private final ConcurrentLinkedQueue<Long> confirmMillis = new ConcurrentLinkedQueue<>();
    private final Set<String> eventsReceived = ConcurrentHashMap.newKeySet();
    private final AtomicInteger badSignatures = new AtomicInteger();

    private int port;
    private JdbcClient db;
    private volatile Process app;

    private record Reply(int code, JsonNode body) {
        String text(String field) {
            return body.path(field).asString();
        }
    }

    @Test
    void moneyStaysCorrectWhileEverythingFails() throws Exception {
        try (var postgres = EmbeddedPostgres.start(); var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
            socket.close();
            db = JdbcClient.create(postgres.getPostgresDatabase());
            HttpServer shopServer = startUnreliableShopServer();
            try {
                app = startApp(postgres);
                createPeople(shopServer.getAddress().getPort());
                Instant start = Instant.now();
                runOrdersWhileKillingTheApp(postgres);
                Duration duration = Duration.between(start, Instant.now());
                waitForRecovery();
                report(duration);
            } finally {
                app.destroyForcibly().waitFor();
                shopServer.stop(0);
            }
        }
    }

    // --- The load ---

    private void runOrdersWhileKillingTheApp(EmbeddedPostgres postgres) throws Exception {
        List<Future<?>> work = new ArrayList<>();
        try (var customers = Executors.newFixedThreadPool(CUSTOMERS_AT_ONCE);
                var agents = Executors.newFixedThreadPool(CUSTOMERS_AT_ONCE)) {
            for (int i = 0; i < ORDERS; i++) {
                int order = i;
                work.add(customers.submit(() -> {
                    placeOrder(order);
                    return finishedOrders.incrementAndGet();
                }));
            }
            for (int agent = 0; agent < AGENTS; agent++) {
                String token = createAgentToken();
                for (int purchase = 0; purchase < PURCHASES_PER_AGENT; purchase++) {
                    String key = "agent-" + agent + "-" + purchase;
                    work.add(agents.submit(() -> {
                        String id = createPayment(key, AGENT_PURCHASE);
                        return send("POST", "/agent/v1/payment_intents/" + id + "/pay", token, null, "");
                    }));
                }
            }
            for (int kill = 1; kill <= KILLS; kill++) {
                while (finishedOrders.get() < ORDERS * kill / (KILLS + 1)) {
                    Thread.sleep(5);
                }
                app.destroyForcibly().waitFor(); // like kill -9: no chance to clean up
                app = startApp(postgres);
            }
            for (Future<?> task : work) {
                task.get();
            }
        }
    }

    private void placeOrder(int order) throws Exception {
        String id = createPayment("order-" + order, amountOf(order));
        String status = confirm(id, "confirm-" + order, randomCard());
        if (status.equals("REQUIRES_PAYMENT_METHOD")) {
            status = confirm(id, "confirm-again-" + order, "pm_card_ok");
        }
        if (status.equals("SUCCEEDED") && order % 10 == 0) {
            send("POST", "/v1/refunds", SHOP_KEY, "refund-" + order,
                    "{\"payment_intent\": \"%s\", \"amount\": 20}".formatted(id));
        }
    }

    private String createPayment(String key, long amount) throws Exception {
        Reply reply = send("POST", "/v1/payment_intents", SHOP_KEY, key,
                "{\"amount\": %d, \"currency\": \"usd\"}".formatted(amount));
        assertThat(reply.code()).as("creating %s: %s", key, reply.body()).isEqualTo(201);
        return reply.text("id");
    }

    private String confirm(String id, String key, String card) throws Exception {
        long start = System.nanoTime();
        Reply reply = send("POST", "/v1/payment_intents/" + id + "/confirm", SHOP_KEY, key,
                "{\"payment_method\": \"" + card + "\"}");
        assertThat(reply.code()).as("confirming %s, even after a crash: %s", key, reply.body()).isEqualTo(200);
        confirmMillis.add((System.nanoTime() - start) / 1_000_000);
        // The bank may have answered since the reply was written, so look the payment up.
        return send("GET", "/v1/payment_intents/" + id, SHOP_KEY, null, "").text("status");
    }

    /** Behaves like an impatient client: often sends twice at once, and retries until it gets a real answer. */
    private Reply send(String method, String path, String bearer, String idempotencyKey, String body)
            throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + bearer)
                .header("Content-Type", "application/json")
                .method(method, BodyPublishers.ofString(body));
        if (idempotencyKey != null) {
            builder.header("Idempotency-Key", idempotencyKey);
        }
        HttpRequest request = builder.build();
        while (true) {
            try {
                if (idempotencyKey != null && ThreadLocalRandom.current().nextInt(100) < 30) {
                    duplicatesSent.incrementAndGet();
                    http.sendAsync(request, BodyHandlers.discarding());
                }
                var response = http.send(request, BodyHandlers.ofString());
                JsonNode reply = json.readTree(response.body());
                boolean retry = response.statusCode() >= 500
                        || reply.path("error").path("code").asString().equals("request_in_progress");
                if (!retry) {
                    return new Reply(response.statusCode(), reply);
                }
            } catch (IOException e) {
                connectionErrors.incrementAndGet(); // the app is down, or died before answering
            }
            Thread.sleep(50);
        }
    }

    private static long amountOf(int order) {
        return 100 + order % 900;
    }

    private static String randomCard() {
        int dice = ThreadLocalRandom.current().nextInt(100);
        return dice < 60 ? "pm_card_ok"
                : dice < 75 ? "pm_card_reply_lost"
                : dice < 90 ? "pm_card_request_lost"
                : "pm_card_declined";
    }

    // --- The surroundings ---

    private Process startApp(EmbeddedPostgres postgres) throws Exception {
        var builder = new ProcessBuilder(
                javaCommand(), LedgerlineApplication.class.getName(),
                "--server.port=" + port,
                "--server.address=127.0.0.1",
                "--management.server.port=0",
                "--spring.datasource.url=" + postgres.getJdbcUrl("postgres", "postgres"),
                "--ledgerline.webhooks.allow-private=true",
                "--ledgerline.webhooks.interval=200ms",
                "--ledgerline.webhooks.backoff=300ms,500ms,1s,1s,2s,2s,3s",
                "--ledgerline.resolver.interval=500ms",
                "--ledgerline.resolver.min-age=1s",
                "--ledgerline.resolver.retry-after=1s",
                "--ledgerline.idempotency.take-over-after=3s",
                "--ledgerline.fake-bank.max-delay=20ms");
        builder.environment().put("CLASSPATH", classpath());
        builder.redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(new File("target/failure-app.log")));
        Process process = builder.start();
        Instant deadline = Instant.now().plusSeconds(60);
        while (true) {
            try {
                http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/balance")).build(),
                        BodyHandlers.discarding());
                return process;
            } catch (IOException e) {
                assertThat(process.isAlive()).as("app started; see target/failure-app.log").isTrue();
                assertThat(Instant.now()).as("app start").isBefore(deadline);
                Thread.sleep(50);
            }
        }
    }

    private static String javaCommand() {
        return System.getProperty("java.home") + "/bin/java";
    }

    /** The Maven test runner hides the real class path in its own property. */
    private static String classpath() {
        return System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    }

    /** Fails 20% of the time, and is completely down for part of the run. */
    private HttpServer startUnreliableShopServer() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int done = finishedOrders.get();
            boolean down = done > ORDERS * 0.55 && done < ORDERS * 0.7;
            boolean fails = down || ThreadLocalRandom.current().nextInt(100) < 20;
            if (!fails) {
                String signature = exchange.getRequestHeaders().getFirst(WebhookSignature.HEADER);
                if (!WebhookSignature.isValid(WEBHOOK_SECRET, signature, body, Instant.now())) {
                    badSignatures.incrementAndGet();
                }
                eventsReceived.add(json.readTree(body).path("id").asString());
            }
            exchange.sendResponseHeaders(fails ? 500 : 200, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    private void createPeople(int shopServerPort) {
        db.sql("INSERT INTO merchants (id, name, api_key_hash) VALUES ('mer_test', 'Shop', ?)")
                .param(Secrets.hash(SHOP_KEY)).update();
        db.sql("INSERT INTO webhook_endpoints (id, merchant_id, url, secret) VALUES ('we_test', 'mer_test', ?, ?)")
                .params("http://localhost:" + shopServerPort + "/", WEBHOOK_SECRET).update();
        db.sql("INSERT INTO wallets (id, name, payment_method, key_hash) VALUES ('wal_test', 'Ana', 'pm_card_reply_lost', 'x')")
                .update();
    }

    private String createAgentToken() {
        String secret = Ids.next("agt");
        db.sql("""
                INSERT INTO agent_tokens (id, wallet_id, merchant_id, secret_hash, currency, max_amount, expires_at)
                VALUES (?, 'wal_test', 'mer_test', ?, 'usd', ?, now() + interval '1 hour')""")
                .params(Ids.next("agt"), Secrets.hash(secret), AGENT_LIMIT).update();
        return secret;
    }

    // --- The verdict ---

    private static final String STUCK = """
            SELECT (SELECT count(*) FROM payment_intents WHERE status = 'PROCESSING')
                 + (SELECT count(*) FROM refunds WHERE status = 'PENDING')
                 + (SELECT count(*) FROM bank_operations WHERE outcome = 'PENDING')""";
    private static final String UNSENT = "SELECT count(*) FROM webhook_deliveries WHERE status = 'PENDING'";

    private void waitForRecovery() throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(60);
        while (count(STUCK) + count(UNSENT) > 0 && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
        }
    }

    private void report(Duration duration) {
        // The bank's own records are the judge, not what our app believes.
        Map<String, Long> mustBeZero = new TreeMap<>();
        mustBeZero.put("payments charged more than once", count("""
                SELECT count(*) FROM (SELECT o.intent_id FROM fake_bank.operations b
                    JOIN bank_operations o ON o.id = b.reference
                    WHERE b.kind = 'SALE' AND b.decline_code IS NULL
                    GROUP BY o.intent_id HAVING count(*) > 1) AS twice"""));
        mustBeZero.put("extra payments created by duplicate requests",
                count("SELECT count(*) FROM payment_intents") - ORDERS - AGENTS * PURCHASES_PER_AGENT);
        mustBeZero.put("payments, refunds or bank operations still stuck", count(STUCK));
        mustBeZero.put("ledger total in cents", count("SELECT sum(amount) FROM ledger_entries"));
        mustBeZero.put("ledger minus bank in cents", count("""
                SELECT (SELECT -sum(amount) FROM ledger_entries WHERE account = 'bank')
                     - (SELECT sum(CASE kind WHEN 'SALE' THEN amount WHEN 'REFUND' THEN -amount ELSE 0 END)
                        FROM fake_bank.operations WHERE decline_code IS NULL)"""));
        mustBeZero.put("operations where we and the bank disagree", count("""
                SELECT count(*) FROM bank_operations o FULL JOIN fake_bank.operations b ON b.reference = o.id
                WHERE o.id IS NULL OR b.reference IS NULL OR o.amount <> b.amount
                   OR (o.outcome = 'APPROVED') <> (b.decline_code IS NULL)"""));
        mustBeZero.put("agents that spent over their limit", count("""
                SELECT count(*) FROM (SELECT i.agent_token_id FROM fake_bank.operations b
                    JOIN bank_operations o ON o.id = b.reference JOIN payment_intents i ON i.id = o.intent_id
                    WHERE b.kind = 'SALE' AND b.decline_code IS NULL AND i.agent_token_id IS NOT NULL
                    GROUP BY i.agent_token_id HAVING sum(b.amount) > %d) AS over""".formatted(AGENT_LIMIT)));
        mustBeZero.put("successful payments without an event", count("""
                SELECT count(*) FROM payment_intents i WHERE status = 'SUCCEEDED' AND NOT EXISTS (
                    SELECT 1 FROM events e WHERE e.type = 'payment_intent.succeeded'
                    AND e.payload::json -> 'data' ->> 'id' = i.id)"""));
        mustBeZero.put("events neither delivered nor in dead letters", count(UNSENT));
        mustBeZero.put("events marked delivered that the shop never got",
                db.sql("SELECT event_id FROM webhook_deliveries WHERE status = 'DELIVERED'").query(String.class)
                        .list().stream().filter(id -> !eventsReceived.contains(id)).count());
        mustBeZero.put("webhooks with a bad signature", (long) badSignatures.get());

        List<Long> times = confirmMillis.stream().sorted().toList();
        long payments = count("SELECT count(*) FROM payment_intents WHERE status = 'SUCCEEDED'");
        System.out.printf("""

                What happened
                  %d payments succeeded in %.1f seconds, with the app killed %d times
                  %d duplicate requests sent, %d connections lost
                  %d bank requests got no answer the first time
                  %d agent purchases allowed, %d refused
                  %d webhook events, %d in dead letters
                  confirm took %d ms (median), %d ms (95th percentile), including time the app was down

                Must all be zero
                """,
                payments, duration.toMillis() / 1000.0, KILLS, duplicatesSent.get(), connectionErrors.get(),
                count("SELECT count(*) FROM fake_bank.operations WHERE payment_method LIKE '%lost'"),
                count("SELECT count(*) FROM agent_attempts WHERE decision = 'ALLOWED'"),
                count("SELECT count(*) FROM agent_attempts WHERE decision LIKE 'REFUSED%'"),
                count("SELECT count(*) FROM events"),
                count("SELECT count(*) FROM webhook_deliveries WHERE status = 'DEAD'"),
                times.get(times.size() / 2), times.get(times.size() * 95 / 100));
        mustBeZero.forEach((check, value) -> System.out.printf("  %6d  %s%n", value, check));
        System.out.println();
        assertThat(mustBeZero).allSatisfy((check, value) -> assertThat(value).as(check).isZero());
        assertThat(payments).as("the test actually did something").isGreaterThan(ORDERS / 2);
    }

    private long count(String sql) {
        return db.sql(sql).query(Long.class).optional().orElse(0L);
    }
}
