package dev.ledgerline.payment;

public enum PaymentStatus {
    /** Waiting for the customer's card, or for another card after a decline. */
    REQUIRES_PAYMENT_METHOD,
    /** An AI agent wants to pay, and its owner has to approve first. */
    REQUIRES_ACTION,
    /** We asked the bank and do not have a final answer yet. */
    PROCESSING,
    /** The money is held and waiting to be captured. */
    REQUIRES_CAPTURE,
    SUCCEEDED,
    CANCELED
}
