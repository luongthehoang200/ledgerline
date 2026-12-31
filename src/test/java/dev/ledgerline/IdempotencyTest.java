package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.idempotency.IdempotencyStore;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;

class IdempotencyTest extends ApiTest {
    private static final String BOOK = "{\"amount\": 5000, \"currency\": \"usd\"}";

    @Autowired IdempotencyStore store;

    @Test
    void sendingTheSameRequestTwiceCreatesOnePayment() throws Exception {
        Reply first = postWithKey("order-1", "", BOOK);
        Reply second = postWithKey("order-1", "", BOOK);

        assertThat(first.code()).isEqualTo(201);
        assertThat(second).isEqualTo(first);
        assertThat(paymentCount()).isEqualTo(1);
    }

    @Test
    void fiftySimultaneousRequestsCreateOnePaymentAndOneCharge() throws Exception {
        // A 409 is allowed but not required: if the first request finishes quickly, the rest get copies of its reply.
        List<Reply> creates = allAtOnce(50, () -> postWithKey("order-1", "", BOOK));
        assertThat(creates).extracting(Reply::code).contains(201).isSubsetOf(201, 409);
        assertThat(paymentCount()).isEqualTo(1);

        String id = id(postWithKey("order-1", "", BOOK));
        String card = "{\"payment_method\": \"pm_card_ok\"}";
        List<Reply> confirms = allAtOnce(50, () -> postWithKey("pay-1", "/" + id + "/confirm", card));
        assertThat(confirms).extracting(Reply::code).contains(200).isSubsetOf(200, 409);
        assertThat(bankOperations(id)).containsExactly("SALE");

        assertThat(postWithKey("pay-1", "/" + id + "/confirm", card).status()).isEqualTo("SUCCEEDED");
    }

    @Test
    void sameKeyWithADifferentRequestIsRefused() throws Exception {
        postWithKey("order-1", "", BOOK);
        Reply reply = postWithKey("order-1", "", BOOK.replace("5000", "9900"));

        assertThat(reply.code()).isEqualTo(422);
        assertThat(reply.error()).isEqualTo("idempotency_key_reused");
        assertThat(paymentCount()).isEqualTo(1);
    }

    @Test
    void crashedRequestCanBeTakenOverAfterAMinute() throws Exception {
        String id = id(postWithKey("order-1", "", BOOK));

        // As if the app died after creating the payment but before saving its response.
        db.sql("UPDATE idempotency_keys SET response_code = NULL WHERE merchant_id = ?").param(merchantId).update();
        assertThat(postWithKey("order-1", "", BOOK).error()).isEqualTo("request_in_progress");

        pretendKeyIsOlder("61 seconds");
        assertThat(id(postWithKey("order-1", "", BOOK))).isEqualTo(id);
        assertThat(paymentCount()).isEqualTo(1);
    }

    /** A crash can come before or after the bank answers. Either way the retry must report the payment, not an error. */
    @ParameterizedTest
    @CsvSource({"pm_card_ok, SUCCEEDED", "pm_card_reply_lost, PROCESSING", "pm_card_declined, REQUIRES_PAYMENT_METHOD"})
    void crashedConfirmReportsThePaymentAndChargesOnce(String card, String status) throws Exception {
        String id = create(5000);
        String body = "{\"payment_method\": \"" + card + "\"}";
        postWithKey("pay-1", "/" + id + "/confirm", body);
        pretendItCrashed();

        Reply retry = postWithKey("pay-1", "/" + id + "/confirm", body);
        assertThat(retry.code()).isEqualTo(200);
        assertThat(retry.status()).isEqualTo(status);
        assertThat(bankOperations(id)).containsExactly("SALE");
    }

    @ParameterizedTest
    @CsvSource({"capture, SUCCEEDED, CAPTURE", "cancel, CANCELED, VOID"})
    void crashedCaptureOrCancelReportsThePayment(String action, String status, String operation) throws Exception {
        String id = create("MANUAL");
        confirm(id, "pm_card_ok");
        postWithKey("finish-1", "/" + id + "/" + action, "");
        pretendItCrashed();

        Reply retry = postWithKey("finish-1", "/" + id + "/" + action, "");
        assertThat(retry.code()).isEqualTo(200);
        assertThat(retry.status()).isEqualTo(status);
        assertThat(bankOperations(id)).containsExactlyInAnyOrder("AUTHORIZE", operation);
    }

    @Test
    void crashedCancelWithNothingHeldReportsThePayment() throws Exception {
        String id = create(5000);
        postWithKey("cancel-1", "/" + id + "/cancel", "");
        pretendItCrashed();

        Reply retry = postWithKey("cancel-1", "/" + id + "/cancel", "");
        assertThat(retry.code()).isEqualTo(200);
        assertThat(retry.status()).isEqualTo("CANCELED");
    }

    @Test
    void aDifferentRequestForAPaidPaymentIsStillRefused() throws Exception {
        String id = paid(5000);
        assertThat(postWithKey("pay-2", "/" + id + "/confirm", "{\"payment_method\": \"pm_card_ok\"}").error())
                .isEqualTo("invalid_status");
        assertThat(postWithKey("cancel-2", "/" + id + "/cancel", "").error()).isEqualTo("invalid_status");
    }

    @Test
    void keyCanBeUsedAgainAfterADay() throws Exception {
        String id = id(postWithKey("order-1", "", BOOK));
        pretendKeyIsOlder("25 hours");
        store.deleteExpired();

        assertThat(id(postWithKey("order-1", "", BOOK))).isNotEqualTo(id);
    }

    @Test
    void twoShopsCanUseTheSameKey() throws Exception {
        String id = id(postWithKey("order-1", "", BOOK));
        newShop();
        Reply other = postWithKey("order-1", "", BOOK);

        assertThat(other.code()).isEqualTo(201);
        assertThat(id(other)).isNotEqualTo(id);
    }

    @Test
    void tooLongKeyIsRefused() throws Exception {
        assertThat(postWithKey("x".repeat(256), "", BOOK).code()).isEqualTo(400);
    }

    private static String id(Reply reply) {
        return reply.body().path("id").asString();
    }

    private int paymentCount() {
        return db.sql("SELECT count(*) FROM payment_intents WHERE merchant_id = ?")
                .param(merchantId).query(Integer.class).single();
    }

    /** As if the app died after doing the work but before saving its response, over a minute ago. */
    private void pretendItCrashed() {
        db.sql("UPDATE idempotency_keys SET response_code = NULL WHERE merchant_id = ?").param(merchantId).update();
        pretendKeyIsOlder("61 seconds");
    }

    private void pretendKeyIsOlder(String age) {
        db.sql("UPDATE idempotency_keys SET started_at = now() - ?::interval WHERE merchant_id = ?")
                .params(age, merchantId).update();
    }
}
