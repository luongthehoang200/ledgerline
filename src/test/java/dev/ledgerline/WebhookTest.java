package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import dev.ledgerline.webhook.WebhookSender;
import dev.ledgerline.webhook.WebhookSignature;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WebhookTest extends ApiTest {
    @Autowired WebhookSender sender;

    record Received(String signature, String body) {}

    final List<Received> received = new CopyOnWriteArrayList<>();
    volatile int answer = 200;
    HttpServer shopServer;
    String secret;

    @BeforeEach
    void startShopServer() throws Exception {
        shopServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        shopServer.createContext("/hook", exchange -> {
            received.add(new Received(exchange.getRequestHeaders().getFirst(WebhookSignature.HEADER),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            exchange.sendResponseHeaders(answer, -1);
            exchange.close();
        });
        shopServer.start();
        String url = "http://localhost:" + shopServer.getAddress().getPort() + "/hook";
        secret = post("/v1/webhook_endpoints", "{\"url\": \"" + url + "\"}").body().path("secret").asString();
    }

    @AfterEach
    void stopShopServer() {
        shopServer.stop(0);
    }

    @Test
    void successIsSentOnceWithAValidSignature() throws Exception {
        String id = paid(5000);
        sender.sendDue();
        sender.sendDue();

        assertThat(received).hasSize(1);
        Received event = received.getFirst();
        assertThat(json.readTree(event.body()).path("type").asString()).isEqualTo("payment_intent.succeeded");
        assertThat(json.readTree(event.body()).path("data").path("id").asString()).isEqualTo(id);

        Instant now = Instant.now();
        assertThat(WebhookSignature.isValid(secret, event.signature(), event.body(), now)).isTrue();
        assertThat(WebhookSignature.isValid(secret, event.signature(), event.body().replace("5000", "1"), now)).isFalse();
        assertThat(WebhookSignature.isValid("other", event.signature(), event.body(), now)).isFalse();
        assertThat(WebhookSignature.isValid(secret, event.signature(), event.body(), now.plus(Duration.ofMinutes(6))))
                .as("an old event cannot be sent again later").isFalse();
        assertThat(WebhookSignature.isValid(secret, null, event.body(), now)).isFalse();
    }

    @Test
    void failedDeliveryWaitsThenTriesAgain() throws Exception {
        answer = 500;
        paid(5000);
        sender.sendDue();
        sender.sendDue();
        assertThat(received).as("the second try must wait").hasSize(1);

        answer = 200;
        skipTheWait();
        sender.sendDue();
        assertThat(received).hasSize(2);
        assertThat(received.get(0).body()).isEqualTo(received.get(1).body());
        assertThat(delivery()).isEqualTo("DELIVERED");
    }

    @Test
    void givesUpAfterEightTriesAndCanBeReplayed() throws Exception {
        answer = 500;
        paid(5000);
        for (int i = 0; i < 10; i++) {
            sender.sendDue();
            skipTheWait();
        }
        assertThat(received).hasSize(8);
        assertThat(delivery()).isEqualTo("DEAD");

        answer = 200;
        String eventId = get("/v1/events").body().path(0).path("id").asString();
        assertThat(post("/v1/events/" + eventId + "/replay", "").code()).isEqualTo(202);
        sender.sendDue();
        assertThat(delivery()).isEqualTo("DELIVERED");

        newShop();
        assertThat(post("/v1/events/" + eventId + "/replay", "").code()).as("another shop's event").isEqualTo(404);
    }

    @Test
    void everyOutcomeHasItsEvent() throws Exception {
        String id = create(5000);
        confirm(id, "pm_card_declined");
        confirm(id, "pm_card_ok");
        post("/v1/refunds", "{\"payment_intent\": \"" + id + "\"}");
        post("/" + create(5000) + "/cancel", "");
        sender.sendDue();
        assertThat(received).extracting(event -> json.readTree(event.body()).path("type").asString())
                .containsExactlyInAnyOrder("payment_intent.payment_failed", "payment_intent.succeeded",
                        "refund.succeeded", "payment_intent.canceled");
    }

    private void skipTheWait() {
        db.sql("UPDATE webhook_deliveries SET next_attempt_at = now()").update();
    }

    private String delivery() throws Exception {
        return get("/v1/events").body().path(0).path("delivery").asString();
    }
}
