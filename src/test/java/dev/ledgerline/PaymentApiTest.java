package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentApiTest extends ApiTest {
    @Test
    void approvedCardSucceeds() throws Exception {
        Reply created = post("", "{\"amount\": 5000, \"currency\": \"usd\"}");
        assertThat(created.code()).isEqualTo(201);
        assertThat(created.status()).isEqualTo("REQUIRES_PAYMENT_METHOD");

        String id = created.body().path("id").asString();
        assertThat(confirm(id, "pm_card_ok").status()).isEqualTo("SUCCEEDED");
        assertThat(get(id).status()).isEqualTo("SUCCEEDED");
        assertThat(bankOperations(id)).containsExactly("SALE");
    }

    @Test
    void declinedCardCanBeReplacedWithAnother() throws Exception {
        String id = create("AUTOMATIC");
        Reply declined = confirm(id, "pm_card_insufficient_funds");
        assertThat(declined.status()).isEqualTo("REQUIRES_PAYMENT_METHOD");
        assertThat(declined.body().path("last_error").asString()).isEqualTo("insufficient_funds");

        Reply paid = confirm(id, "pm_card_ok");
        assertThat(paid.status()).isEqualTo("SUCCEEDED");
        assertThat(paid.body().path("last_error").isNull()).isTrue();
    }

    @Test
    void manualCaptureHoldsThenTakesTheMoney() throws Exception {
        String id = create("MANUAL");
        assertThat(confirm(id, "pm_card_ok").status()).isEqualTo("REQUIRES_CAPTURE");
        assertThat(post("/" + id + "/capture", "").status()).isEqualTo("SUCCEEDED");
        assertThat(bankOperations(id)).containsExactlyInAnyOrder("AUTHORIZE", "CAPTURE");
    }

    @Test
    void cancelingReleasesHeldMoneyButSkipsTheBankWhenNothingIsHeld() throws Exception {
        String held = create("MANUAL");
        confirm(held, "pm_card_ok");
        assertThat(post("/" + held + "/cancel", "").status()).isEqualTo("CANCELED");
        assertThat(bankOperations(held)).containsExactlyInAnyOrder("AUTHORIZE", "VOID");

        String untouched = create("AUTOMATIC");
        assertThat(post("/" + untouched + "/cancel", "").status()).isEqualTo("CANCELED");
        assertThat(bankOperations(untouched)).isEmpty();
    }

    @Test
    void illegalMovesAreRejected() throws Exception {
        String id = create("AUTOMATIC");
        assertThat(post("/" + id + "/capture", "").error()).isEqualTo("invalid_status");
        confirm(id, "pm_card_ok");
        for (Reply reply : List.of(confirm(id, "pm_card_ok"), post("/" + id + "/capture", ""),
                post("/" + id + "/cancel", ""))) {
            assertThat(reply.code()).isEqualTo(409);
            assertThat(reply.error()).isEqualTo("invalid_status");
        }
        assertThat(get(id).status()).isEqualTo("SUCCEEDED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"pm_card_reply_lost", "pm_card_request_lost"})
    void lostMessageIsResolvedWithExactlyOneCharge(String card) throws Exception {
        String id = create("AUTOMATIC");
        assertThat(confirm(id, card).status()).isEqualTo("PROCESSING");
        assertThat(confirm(id, "pm_card_ok").code()).as("no second attempt while unsure").isEqualTo(409);

        resolver.resolve(Duration.ZERO);
        resolver.resolve(Duration.ZERO);

        assertThat(get(id).status()).isEqualTo("SUCCEEDED");
        assertThat(bankOperations(id)).containsExactly("SALE");
    }

    @Test
    void simultaneousConfirmsChargeOnce() throws Exception {
        String id = create("AUTOMATIC");
        List<Integer> codes = allAtOnce(20, () -> confirm(id, "pm_card_ok")).stream().map(Reply::code).toList();
        assertThat(codes).containsOnly(200, 409);
        assertThat(codes).filteredOn(code -> code == 200).hasSize(1);
        assertThat(bankOperations(id)).containsExactly("SALE");
    }

    @Test
    void shopsCannotSeeEachOthersPayments() throws Exception {
        String id = create("AUTOMATIC");
        newShop();
        assertThat(get(id).code()).isEqualTo(404);
        assertThat(confirm(id, "pm_card_ok").code()).isEqualTo(404);
        key = "wrong";
        assertThat(get(id).code()).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"amount\": -5, \"currency\": \"usd\"}", "{\"amount\": 50.5, \"currency\": \"usd\"}",
        "{\"currency\": \"usd\"}", "{\"amount\": 5000}", "not json"})
    void badRequestsAreRejected(String body) throws Exception {
        Reply reply = post("", body);
        assertThat(reply.code()).isEqualTo(400);
        assertThat(reply.error()).isEqualTo("invalid_request");
    }
}
