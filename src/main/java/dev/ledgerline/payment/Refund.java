package dev.ledgerline.payment;

import java.time.Instant;

/** Money going back to the customer. The amount is in cents. */
public record Refund(String id, String paymentIntent, long amount, Status status, Instant createdAt) {
    public enum Status { PENDING, SUCCEEDED, FAILED }
}
