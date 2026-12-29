package dev.ledgerline.payment;

import dev.ledgerline.Ids;
import dev.ledgerline.agent.AgentTokens;
import dev.ledgerline.api.ApiException;
import dev.ledgerline.bank.Bank;
import dev.ledgerline.bank.BankOperationKind;
import dev.ledgerline.idempotency.IdempotencyStore;
import dev.ledgerline.ledger.Ledger;
import dev.ledgerline.payment.PaymentIntent.CaptureMethod;
import dev.ledgerline.webhook.Webhooks;
import java.util.List;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves payments through their statuses. Every bank call has three parts:
 *
 * <ol>
 *   <li>{@link #begin}: save what we are about to ask (one transaction).
 *   <li>Call the bank with no transaction open, so a slow bank cannot tie up the database.
 *   <li>{@link #settle}: save the answer, the ledger entries and the webhook event
 *       (a second transaction, so all of them happen or none do).
 * </ol>
 *
 * If we crash or time out after part 1, the operation stays PENDING and
 * {@link PendingOperationResolver} asks again using the same reference.
 */
@Service
public class PaymentService {
    private final PaymentStore store;
    private final BankOperations operations;
    private final Ledger ledger;
    private final Webhooks webhooks;
    private final AgentTokens agentTokens;
    private final IdempotencyStore idempotency;
    private final TransactionTemplate tx;

    PaymentService(PaymentStore store, BankOperations operations, Ledger ledger, Webhooks webhooks,
            AgentTokens agentTokens, IdempotencyStore idempotency, TransactionTemplate tx) {
        this.store = store;
        this.operations = operations;
        this.ledger = ledger;
        this.webhooks = webhooks;
        this.agentTokens = agentTokens;
        this.idempotency = idempotency;
        this.tx = tx;
    }

    /** The request id is null when the shop sent no Idempotency-Key. */
    public PaymentIntent create(String merchantId, long amount, String currency, CaptureMethod captureMethod,
            String requestId) {
        String id = Ids.next("pi");
        if (store.insert(id, merchantId, amount, currency, captureMethod, requestId)) {
            return get(id);
        }
        // This request crashed after creating its payment and is now running again.
        return store.findByRequest(requestId).orElseThrow();
    }

    public PaymentIntent get(String merchantId, String id) {
        return ownedBy(merchantId, get(id));
    }

    /** Not limited to one shop, so callers must check who is asking. */
    public PaymentIntent get(String id) {
        return store.find(id).orElseThrow(() -> ApiException.notFound(id));
    }

    public List<PaymentIntent> page(String merchantId, String startingAfter, int limit) {
        if (startingAfter != null) {
            get(merchantId, startingAfter); // 404 if it is not this shop's
        }
        return store.page(merchantId, startingAfter, limit);
    }

    // The request id below is null without an Idempotency-Key. With one, a request that crashed after
    // saving its work and is now running again reports the payment as it is, instead of acting twice.

    public PaymentIntent confirm(String merchantId, String id, String paymentMethod, String requestId) {
        return act(merchantId, id, requestId, intent -> beginCharge(intent, paymentMethod, null));
    }

    public PaymentIntent capture(String merchantId, String id, String requestId) {
        return act(merchantId, id, requestId, intent ->
                begin(intent, BankOperationKind.CAPTURE, intent.paymentMethod(), intent.agentTokenId()));
    }

    public PaymentIntent cancel(String merchantId, String id, String requestId) {
        return act(merchantId, id, requestId, intent -> {
            if (intent.status() == PaymentStatus.REQUIRES_PAYMENT_METHOD
                    || intent.status() == PaymentStatus.REQUIRES_ACTION) {
                store.update(id, PaymentStatus.CANCELED, intent.paymentMethod(), null, null);
                webhooks.emit(merchantId, "payment_intent.canceled", get(id));
                return null;
            }
            // Money is already held, so the bank has to release it.
            return begin(intent, BankOperationKind.VOID, intent.paymentMethod(), intent.agentTokenId());
        });
    }

    /** The action returns what to ask the bank, or null if there is nothing to ask. */
    private PaymentIntent act(String merchantId, String id, String requestId,
            Function<PaymentIntent, PendingOperation> action) {
        PendingOperation operation = tx.execute(status -> {
            PaymentIntent intent = ownedBy(merchantId, lock(id));
            return idempotency.firstToSaveWork(requestId) ? action.apply(intent) : null;
        });
        return operation == null ? get(id) : finish(operation);
    }

    // --- Building blocks for callers that run their own transaction, such as agent payments ---

    /** Makes other requests for this payment wait until the current transaction ends. */
    public PaymentIntent lock(String id) {
        return store.findAndLock(id).orElseThrow(() -> ApiException.notFound(id));
    }

    /** The agent token id is null when a person pays. */
    public PendingOperation beginCharge(PaymentIntent intent, String paymentMethod, String agentTokenId) {
        BankOperationKind kind = intent.captureMethod() == CaptureMethod.AUTOMATIC
                ? BankOperationKind.SALE
                : BankOperationKind.AUTHORIZE;
        return begin(intent, kind, paymentMethod, agentTokenId);
    }

    public PaymentIntent finish(PendingOperation operation) {
        operations.askBank(operation, answer -> settle(operation, answer));
        return get(operation.intentId());
    }

    public void waitForApproval(PaymentIntent intent, String agentTokenId) {
        store.update(intent.id(), PaymentStatus.REQUIRES_ACTION, null, null, agentTokenId);
    }

    public PaymentIntent stopWaiting(PaymentIntent intent) {
        store.update(intent.id(), PaymentStatus.REQUIRES_PAYMENT_METHOD, null, null, null);
        return get(intent.id());
    }

    private PendingOperation begin(PaymentIntent intent, BankOperationKind kind, String paymentMethod,
            String agentTokenId) {
        if (intent.status() != kind.from) {
            throw ApiException.wrongStatus(kind, intent.status());
        }
        store.update(intent.id(), PaymentStatus.PROCESSING, paymentMethod, null, agentTokenId);
        return operations.save(intent, kind, intent.amount(), paymentMethod, null);
    }

    private void settle(PendingOperation operation, Bank.Answer answer) {
        BankOperationKind kind = operation.request().kind();
        tx.executeWithoutResult(status -> {
            if (!operations.settle(operation, answer)) {
                return;
            }
            PaymentIntent before = get(operation.intentId());
            PaymentStatus next = answer.approved() ? kind.ifApproved : kind.ifDeclined;
            boolean nothingTaken = next == PaymentStatus.REQUIRES_PAYMENT_METHOD || next == PaymentStatus.CANCELED;
            if (nothingTaken && before.agentTokenId() != null) {
                agentTokens.giveBack(before.agentTokenId(), before.amount());
            }
            store.update(before.id(), next, before.paymentMethod(), answer.declineCode(),
                    nothingTaken ? null : before.agentTokenId());

            PaymentIntent after = get(before.id());
            if (answer.approved() && kind.takesMoney()) {
                ledger.recordPayment(after);
                webhooks.emit(after.merchantId(), "payment_intent.succeeded", after);
            } else if (next == PaymentStatus.CANCELED) {
                webhooks.emit(after.merchantId(), "payment_intent.canceled", after);
            } else if (!answer.approved()) {
                webhooks.emit(after.merchantId(), "payment_intent.payment_failed", after);
            }
        });
    }

    private static PaymentIntent ownedBy(String merchantId, PaymentIntent intent) {
        if (!intent.merchantId().equals(merchantId)) {
            throw ApiException.notFound(intent.id());
        }
        return intent;
    }
}
