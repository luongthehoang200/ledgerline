package dev.ledgerline.demo;

import dev.ledgerline.api.ApiException;
import dev.ledgerline.ledger.Reconciliation;
import dev.ledgerline.payment.PaymentIntent;
import dev.ledgerline.paywall.Paywall;
import dev.ledgerline.webhook.WebhookSignature;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** Plays the outside world for the demo: a paid report, and Ben's own server. */
@RestController
@RequestMapping("/demo")
@ConditionalOnProperty("ledgerline.demo")
class DemoController {
    private static final String REPORT = "/demo/report";
    private static final long REPORT_PRICE = 50;

    private final DemoData data;
    private final Paywall paywall;
    private final Reconciliation reconciliation;
    private final JsonMapper json;

    private volatile boolean bensServerIsUp = true;
    private final Set<String> eventsBenHandled = ConcurrentHashMap.newKeySet();

    DemoController(DemoData data, Paywall paywall, Reconciliation reconciliation, JsonMapper json) {
        this.data = data;
        this.paywall = paywall;
        this.reconciliation = reconciliation;
        this.json = json;
    }

    record PaymentRequired(String error, long amount, String currency, String paymentIntent, String howToPay) {}

    record BensServer(boolean up, int eventsHandled) {}

    /** Costs 50 cents per request. */
    @GetMapping("/report")
    ResponseEntity<Object> report(@RequestHeader(name = "Payment-Proof", required = false) String proof) {
        if (proof == null) {
            PaymentIntent intent = paywall.charge(data.bensShopId(), REPORT, REPORT_PRICE);
            return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED).body(new PaymentRequired("payment_required",
                    intent.amount(), intent.currency(), intent.id(),
                    "Pay this payment, then repeat the request with the proof in the Payment-Proof header."));
        }
        if (!paywall.redeem(REPORT, proof)) {
            throw ApiException.badProof();
        }
        return ResponseEntity.ok(Map.of(
                "title", "Bestselling books this week",
                "books", List.of("The Ledger", "Exactly Once", "A Short History of Money")));
    }

    /** What a shop's server should do: check the signature, then ignore events it has already seen. */
    @PostMapping("/webhooks")
    ResponseEntity<Void> bensWebhook(@RequestHeader(WebhookSignature.HEADER) String signature,
            @RequestBody String body) {
        if (!bensServerIsUp) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        if (!WebhookSignature.isValid(data.webhookSecret(), signature, body, Instant.now())) {
            return ResponseEntity.badRequest().build();
        }
        eventsBenHandled.add(json.readTree(body).path("id").asString());
        return ResponseEntity.ok().build();
    }

    @GetMapping("/bens_server")
    BensServer bensServer() {
        return new BensServer(bensServerIsUp, eventsBenHandled.size());
    }

    @PostMapping("/bens_server")
    BensServer setBensServer(@RequestParam boolean up) {
        bensServerIsUp = up;
        return bensServer();
    }

    @GetMapping("/reconciliation")
    List<Reconciliation.Difference> reconciliation() {
        return reconciliation.recentDifferences();
    }
}
