package dev.ledgerline.payment;

import dev.ledgerline.bank.BankOperationKind;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Regularly asks the bank again about payments and refunds that never got an answer. */
@Component
public class PendingOperationResolver {
    private static final Logger log = LoggerFactory.getLogger(PendingOperationResolver.class);

    private final BankOperations operations;
    private final PaymentService payments;
    private final RefundService refunds;
    private final Duration minAge;

    PendingOperationResolver(BankOperations operations, PaymentService payments, RefundService refunds,
            @Value("${ledgerline.resolver.min-age}") Duration minAge) {
        this.operations = operations;
        this.payments = payments;
        this.refunds = refunds;
        this.minAge = minAge;
    }

    @Scheduled(fixedDelayString = "${ledgerline.resolver.interval}",
            initialDelayString = "${ledgerline.resolver.interval}")
    void run() {
        resolve(minAge);
    }

    public void resolve(Duration olderThan) {
        for (PendingOperation operation : operations.pending(olderThan)) {
            try {
                if (operation.request().kind() == BankOperationKind.REFUND) {
                    refunds.finish(operation);
                } else {
                    payments.finish(operation);
                }
            } catch (RuntimeException e) {
                log.warn("Could not resolve {}; will retry", operation.request().reference(), e);
            }
        }
    }
}
