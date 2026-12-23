package dev.ledgerline.api;

import static dev.ledgerline.api.ApiKeyInterceptor.MERCHANT_ID;

import dev.ledgerline.ledger.Ledger;
import dev.ledgerline.payment.Refund;
import dev.ledgerline.payment.RefundService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Refunds and the shop's balance. */
@RestController
@RequestMapping("/v1")
class MoneyController {
    private final RefundService refunds;
    private final Ledger ledger;

    MoneyController(RefundService refunds, Ledger ledger) {
        this.refunds = refunds;
        this.ledger = ledger;
    }

    /** Leave out the amount to refund everything that is left. */
    record RefundRequest(@NotBlank String paymentIntent, @Min(1) Long amount) {}

    record Balance(long amount, String currency) {}

    @PostMapping("/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    Refund refund(@RequestAttribute(MERCHANT_ID) String merchantId,
            @RequestAttribute(required = false) String requestId, @Valid @RequestBody RefundRequest body) {
        return refunds.create(merchantId, body.paymentIntent(), body.amount(), requestId);
    }

    @GetMapping("/balance")
    Balance balance(@RequestAttribute(MERCHANT_ID) String merchantId) {
        return new Balance(ledger.balance(merchantId), "usd");
    }
}
