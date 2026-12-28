package dev.ledgerline.api;

import static dev.ledgerline.api.ApiKeyInterceptor.MERCHANT_ID;

import dev.ledgerline.webhook.Webhooks;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1")
class WebhookController {
    private final Webhooks webhooks;

    WebhookController(Webhooks webhooks) {
        this.webhooks = webhooks;
    }

    record RegisterRequest(@NotBlank String url) {}

    @PostMapping("/webhook_endpoints")
    @ResponseStatus(HttpStatus.CREATED)
    Webhooks.Endpoint register(@RequestAttribute(MERCHANT_ID) String merchantId,
            @Valid @RequestBody RegisterRequest body) {
        return webhooks.register(merchantId, body.url());
    }

    @GetMapping("/events")
    ResponseEntity<List<Webhooks.EventSummary>> events(@RequestAttribute(MERCHANT_ID) String merchantId,
            @RequestParam(name = "starting_after", required = false) String startingAfter,
            @RequestParam(defaultValue = Page.DEFAULT_LIMIT) @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return Page.of(webhooks.page(merchantId, startingAfter, limit), limit, Webhooks.EventSummary::id);
    }

    @PostMapping("/events/{id}/replay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void replay(@RequestAttribute(MERCHANT_ID) String merchantId, @PathVariable String id) {
        webhooks.replay(merchantId, id);
    }
}
