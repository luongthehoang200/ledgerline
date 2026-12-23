package dev.ledgerline.api;

import dev.ledgerline.bank.BankOperationKind;
import dev.ledgerline.payment.PaymentStatus;
import java.util.Locale;
import org.springframework.http.HttpStatus;

/** An error the caller should see, with a stable code their program can check. */
public class ApiException extends RuntimeException {
    final HttpStatus status;
    final String code;

    private ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static ApiException notFound(String id) {
        return new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found: " + id);
    }

    public static ApiException wrongStatus(BankOperationKind kind, PaymentStatus actual) {
        return new ApiException(HttpStatus.CONFLICT, "invalid_status",
                "Cannot %s a payment that is %s; it must be %s.".formatted(kind, actual, kind.from));
    }

    public static ApiException refundTooLarge(long left) {
        return new ApiException(HttpStatus.BAD_REQUEST, "refund_too_large",
                "Only %d cents of this payment can still be refunded.".formatted(left));
    }

    public static ApiException badWebhookUrl(String problem) {
        return new ApiException(HttpStatus.BAD_REQUEST, "invalid_webhook_url", "The webhook URL " + problem + ".");
    }

    /** The reason is one of REVOKED, EXPIRED, WRONG_SHOP, WRONG_CURRENCY or OVER_LIMIT. */
    public static ApiException agentRefused(String reason) {
        return new ApiException(HttpStatus.FORBIDDEN, "agent_" + reason.toLowerCase(Locale.ROOT),
                "This agent token may not make this payment: " + reason + ".");
    }

    public static ApiException badProof() {
        return new ApiException(HttpStatus.FORBIDDEN, "invalid_proof",
                "This proof of payment is wrong, already used, expired or for something else.");
    }

    public static ApiException badIdempotencyKey(int maxLength) {
        return new ApiException(HttpStatus.BAD_REQUEST, "invalid_request",
                "Idempotency-Key must have 1 to %d characters.".formatted(maxLength));
    }

    public static ApiException stillRunning() {
        return new ApiException(HttpStatus.CONFLICT, "request_in_progress",
                "A request with this Idempotency-Key is still running. Try again shortly.");
    }

    public static ApiException keyReused() {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "idempotency_key_reused",
                "This Idempotency-Key was already used for a different request.");
    }

    static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized",
                "Send a valid key in the header 'Authorization: Bearer <key>'.");
    }
}
