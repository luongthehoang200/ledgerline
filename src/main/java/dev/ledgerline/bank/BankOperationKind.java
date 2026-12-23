package dev.ledgerline.bank;

import static dev.ledgerline.payment.PaymentStatus.CANCELED;
import static dev.ledgerline.payment.PaymentStatus.REQUIRES_CAPTURE;
import static dev.ledgerline.payment.PaymentStatus.REQUIRES_PAYMENT_METHOD;
import static dev.ledgerline.payment.PaymentStatus.SUCCEEDED;

import dev.ledgerline.payment.PaymentStatus;

/**
 * What we can ask the bank to do. Together these rows are the state machine:
 * the status a payment must be in, and where it goes when the bank answers.
 */
public enum BankOperationKind {
    /*         must start in            if approved       if declined */
    /** Hold and take the money in one go. */
    SALE(      REQUIRES_PAYMENT_METHOD, SUCCEEDED,        REQUIRES_PAYMENT_METHOD),
    /** Hold the money only. */
    AUTHORIZE( REQUIRES_PAYMENT_METHOD, REQUIRES_CAPTURE, REQUIRES_PAYMENT_METHOD),
    /** Take money that is already held. */
    CAPTURE(   REQUIRES_CAPTURE,        SUCCEEDED,        REQUIRES_CAPTURE),
    /** Release money that is held. */
    VOID(      REQUIRES_CAPTURE,        CANCELED,         REQUIRES_CAPTURE),
    /** Send money back. The payment stays SUCCEEDED; the refund has its own status. */
    REFUND(    SUCCEEDED,               SUCCEEDED,        SUCCEEDED);

    public final PaymentStatus from;
    public final PaymentStatus ifApproved;
    public final PaymentStatus ifDeclined;

    /** Does an approval mean the customer has now paid? */
    public boolean takesMoney() {
        return this == SALE || this == CAPTURE;
    }

    BankOperationKind(PaymentStatus from, PaymentStatus ifApproved, PaymentStatus ifDeclined) {
        this.from = from;
        this.ifApproved = ifApproved;
        this.ifDeclined = ifDeclined;
    }
}
