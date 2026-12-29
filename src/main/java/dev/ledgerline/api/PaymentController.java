package dev.ledgerline.api;

import static dev.ledgerline.api.ApiKeyInterceptor.MERCHANT_ID;

import dev.ledgerline.payment.PaymentIntent;
import dev.ledgerline.payment.PaymentIntent.CaptureMethod;
import dev.ledgerline.payment.PaymentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
@RequestMapping("/v1/payment_intents")
class PaymentController {
    private final PaymentService payments;

    PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    /** Amount is in cents. Capture method defaults to AUTOMATIC. */
    record CreateRequest(
            @NotNull @Min(50) @Max(99_999_999) Long amount,
            @NotNull @Pattern(regexp = "usd", message = "must be usd") String currency,
            CaptureMethod captureMethod) {}

    record ConfirmRequest(@NotBlank String paymentMethod) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    PaymentIntent create(@RequestAttribute(MERCHANT_ID) String merchantId,
            @RequestAttribute(required = false) String requestId, @Valid @RequestBody CreateRequest body) {
        CaptureMethod captureMethod = body.captureMethod() == null ? CaptureMethod.AUTOMATIC : body.captureMethod();
        return payments.create(merchantId, body.amount(), body.currency(), captureMethod, requestId);
    }

    @GetMapping
    ResponseEntity<List<PaymentIntent>> list(@RequestAttribute(MERCHANT_ID) String merchantId,
            @RequestParam(name = "starting_after", required = false) String startingAfter,
            @RequestParam(defaultValue = Page.DEFAULT_LIMIT) @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return Page.of(payments.page(merchantId, startingAfter, limit), limit, PaymentIntent::id);
    }

    @GetMapping("/{id}")
    PaymentIntent get(@RequestAttribute(MERCHANT_ID) String merchantId, @PathVariable String id) {
        return payments.get(merchantId, id);
    }

    @PostMapping("/{id}/confirm")
    PaymentIntent confirm(@RequestAttribute(MERCHANT_ID) String merchantId, @PathVariable String id,
            @RequestAttribute(required = false) String requestId, @Valid @RequestBody ConfirmRequest body) {
        return payments.confirm(merchantId, id, body.paymentMethod(), requestId);
    }

    @PostMapping("/{id}/capture")
    PaymentIntent capture(@RequestAttribute(MERCHANT_ID) String merchantId, @PathVariable String id,
            @RequestAttribute(required = false) String requestId) {
        return payments.capture(merchantId, id, requestId);
    }

    @PostMapping("/{id}/cancel")
    PaymentIntent cancel(@RequestAttribute(MERCHANT_ID) String merchantId, @PathVariable String id,
            @RequestAttribute(required = false) String requestId) {
        return payments.cancel(merchantId, id, requestId);
    }
}
