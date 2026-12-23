package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.idempotency.IdempotencyStore;
import java.util.List;
import org.junit.jupiter.api.Test;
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
        List<Reply> creates = allAtOnce(50, () -> postWithKey("order-1", "", BOOK));
        assertThat(creates).extracting(Reply::code).contains(201).containsOnly(201, 409);
        assertThat(paymentCount()).isEqualTo(1);

        String id = id(postWithKey("order-1", "", BOOK));
        String card = "{\"payment_method\": \"pm_card_ok\"}";
        List<Reply> confirms = allAtOnce(50, () -> postWithKey("pay-1", "/" + id + "/confirm", card));
        assertThat(confirms).extracting(Reply::code).contains(200).containsOnly(200, 409);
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

    private void pretendKeyIsOlder(String age) {
        db.sql("UPDATE idempotency_keys SET started_at = now() - ?::interval WHERE merchant_id = ?")
                .params(age, merchantId).update();
    }
}
