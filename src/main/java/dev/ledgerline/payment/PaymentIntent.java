package dev.ledgerline.payment;

import java.time.Instant;

/** One attempt by a customer to pay a merchant. The amount is in cents. */
public record PaymentIntent(
        String id,
        String merchantId,
        long amount,
        String currency,
        CaptureMethod captureMethod,
        PaymentStatus status,
        String paymentMethod,
        String lastError,
        String agentTokenId,
        Instant createdAt) {

    public enum CaptureMethod { AUTOMATIC, MANUAL }
}
