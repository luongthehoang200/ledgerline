package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.ledger.Fees;
import dev.ledgerline.ledger.Reconciliation;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class LedgerTest extends ApiTest {
    @Autowired Reconciliation reconciliation;
    @Autowired TransactionTemplate tx;

    @ParameterizedTest
    @CsvSource({"5000, 175", "50, 31", "1000, 59", "500, 45", "99999999, 2900030"}) // 14.5 rounds up to 15
    void feeIsTwoPointNinePercentPlusThirtyCents(long amount, long fee) {
        assertThat(Fees.on(amount)).isEqualTo(fee);
    }

    @Test
    void paymentIsSplitBetweenShopAndFeeAndRefundKeepsTheFee() throws Exception {
        String id = paid(5000);
        assertThat(balance()).isEqualTo(4825);
        assertThat(refund(id, null).status()).isEqualTo("SUCCEEDED");
        assertThat(balance()).isEqualTo(-175);
    }

    @Test
    void declinedAndHeldPaymentsMoveNoMoney() throws Exception {
        confirm(create(5000), "pm_card_declined");
        String held = create("MANUAL");
        confirm(held, "pm_card_ok");
        assertThat(balance()).isZero();
        post("/" + held + "/capture", "");
        assertThat(balance()).isEqualTo(4825);
    }

    @Test
    void refundsCannotExceedThePayment() throws Exception {
        String id = paid(5000);
        assertThat(refund(id, 3000L).code()).isEqualTo(201);
        assertThat(refund(id, 2001L).error()).isEqualTo("refund_too_large");
        assertThat(refund(id, null).body().path("amount").asLong()).isEqualTo(2000);
        assertThat(refund(id, null).error()).isEqualTo("refund_too_large");
        assertThat(refund(create(5000), 100L).error()).isEqualTo("invalid_status");
    }

    @Test
    void simultaneousRefundsCannotExceedThePayment() throws Exception {
        String id = paid(5000);
        List<Reply> replies = allAtOnce(20, () -> refund(id, 1000L));
        assertThat(replies).filteredOn(reply -> reply.code() == 201).hasSize(5);
        assertThat(balance()).isEqualTo(4825 - 5000);
    }

    @Test
    void sameRefundRequestTwiceRefundsOnce() throws Exception {
        String id = paid(5000);
        String body = "{\"payment_intent\": \"" + id + "\", \"amount\": 1000}";
        Reply first = postWithKey("refund-1", "/v1/refunds", body);
        assertThat(postWithKey("refund-1", "/v1/refunds", body)).isEqualTo(first);
        assertThat(balance()).isEqualTo(3825);
    }

    @Test
    void refundWithLostReplyIsFinishedLater() throws Exception {
        String id = create(5000);
        confirm(id, "pm_card_reply_lost");
        resolver.resolve(Duration.ZERO);

        assertThat(refund(id, 1000L).status()).isEqualTo("PENDING");
        assertThat(refund(id, 4001L).error()).as("a pending refund counts").isEqualTo("refund_too_large");
        resolver.resolve(Duration.ZERO);
        assertThat(balance()).isEqualTo(3825);
        assertThat(bankOperations(id)).containsExactlyInAnyOrder("SALE", "REFUND");
    }

    @Test
    void failedRefundMovesNothingAndCanBeTriedAgain() throws Exception {
        String id = create(5000);
        confirm(id, "pm_card_refund_fails");
        assertThat(refund(id, null).status()).isEqualTo("FAILED");
        assertThat(balance()).isEqualTo(4825);
        assertThat(refund(id, null).code()).isEqualTo(201);
    }

    @Test
    void shopCannotRefundAnothersPayment() throws Exception {
        String id = paid(5000);
        newShop();
        assertThat(refund(id, null).code()).isEqualTo(404);
    }

    @Test
    void databaseRefusesUnbalancedOrEditedEntries() throws Exception {
        String id = paid(5000);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            db.sql("INSERT INTO ledger_transactions (id, kind, intent_id) VALUES ('bad', 'PAYMENT', ?)").param(id).update();
            db.sql("INSERT INTO ledger_entries (transaction_id, account, amount) VALUES ('bad', 'fees', 1)").update();
        })).hasStackTraceContaining("does not total zero");
        assertThatThrownBy(() -> db.sql("UPDATE ledger_entries SET amount = 0").update())
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> db.sql("DELETE FROM ledger_entries").update())
                .hasStackTraceContaining("append-only");
    }

    @Test
    void reconciliationFindsEveryKindOfDifference() throws Exception {
        String changed = operationOf(paid(5000));
        String missing = operationOf(paid(5000));
        assertThat(reconciliation.recentDifferences()).isEmpty();
        try {
            db.sql("UPDATE fake_bank.operations SET amount = 4500 WHERE reference = ?").param(changed).update();
            db.sql("UPDATE fake_bank.operations SET decline_code = 'lost' WHERE reference = ?").param(missing).update();
            db.sql("INSERT INTO fake_bank.operations (reference, kind, amount, payment_method) VALUES ('op_unknown', 'SALE', 100, 'pm_card_ok')").update();
            assertThat(reconciliation.recentDifferences()).extracting(Reconciliation.Difference::reference)
                    .containsExactlyInAnyOrder(changed, missing, "op_unknown");
        } finally {
            db.sql("UPDATE fake_bank.operations SET amount = 5000 WHERE reference = ?").param(changed).update();
            db.sql("UPDATE fake_bank.operations SET decline_code = NULL WHERE reference = ?").param(missing).update();
            db.sql("DELETE FROM fake_bank.operations WHERE reference = 'op_unknown'").update();
        }
    }

    @Test
    void reconciliationNoticesAMissingLedgerEntry() throws Exception {
        paid(5000);
        assertThat(reconciliation.recentDifferences()).isEmpty();
        // As if a bug had settled a payment without recording it.
        String id = operationOf(held());
        db.sql("UPDATE bank_operations SET kind = 'SALE' WHERE id = ?").param(id).update();
        db.sql("UPDATE fake_bank.operations SET kind = 'SALE' WHERE reference = ?").param(id).update();
        try {
            assertThat(reconciliation.recentDifferences()).singleElement()
                    .satisfies(difference -> assertThat(difference.problem()).contains("ledger"));
        } finally {
            db.sql("UPDATE bank_operations SET kind = 'AUTHORIZE' WHERE id = ?").param(id).update();
            db.sql("UPDATE fake_bank.operations SET kind = 'AUTHORIZE' WHERE reference = ?").param(id).update();
        }
    }

    @Test
    void answerThatArrivesDaysLaterIsStillCompared() throws Exception {
        String id = create(5000);
        confirm(id, "pm_card_reply_lost");
        String reference = operationOf(id);
        db.sql("UPDATE fake_bank.operations SET processed_at = now() - interval '5 days', amount = 4500 WHERE reference = ?")
                .param(reference).update();
        resolver.resolve(Duration.ZERO);
        try {
            assertThat(reconciliation.recentDifferences()).extracting(Reconciliation.Difference::reference)
                    .containsExactly(reference);
        } finally {
            db.sql("UPDATE fake_bank.operations SET amount = 5000 WHERE reference = ?").param(reference).update();
        }
    }

    private String held() throws Exception {
        String id = create("MANUAL");
        confirm(id, "pm_card_ok");
        return id;
    }

    private Reply refund(String id, Long amount) throws Exception {
        String amountField = amount == null ? "" : ", \"amount\": " + amount;
        return post("/v1/refunds", "{\"payment_intent\": \"" + id + "\"" + amountField + "}");
    }

    private long balance() throws Exception {
        return get("/v1/balance").body().path("amount").asLong();
    }

    private String operationOf(String intentId) {
        return db.sql("SELECT id FROM bank_operations WHERE intent_id = ?")
                .param(intentId).query(String.class).single();
    }
}
