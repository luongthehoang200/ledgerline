package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse.BodyHandlers;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PaginationTest extends ApiTest {

    @Test
    void followingTheLinksShowsEveryPaymentOnceNewestFirst() throws Exception {
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            expected.addFirst(create(5000));
        }
        // Equal times are the hard case: without the id as a tie-breaker, items would be skipped.
        assertThat(allIds("/v1/payment_intents?limit=3")).isEqualTo(expected);
        db.sql("UPDATE payment_intents SET created_at = now() WHERE merchant_id = ?").param(merchantId).update();
        assertThat(allIds("/v1/payment_intents?limit=3")).hasSize(7).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void newPaymentsDoNotShiftTheNextPage() throws Exception {
        String oldest = create(5000);
        String newest = create(5000);
        create(5000);
        create(5000);
        assertThat(get("/v1/payment_intents?limit=1&starting_after=" + newest).body().path(0).path("id").asString())
                .isEqualTo(oldest);
    }

    @Test
    void eventsWithSeveralEndpointsAreNotCutOff() throws Exception {
        for (int i = 0; i < 2; i++) {
            db.sql("INSERT INTO webhook_endpoints (id, merchant_id, url, secret) VALUES (?, ?, 'http://localhost:1', 'x')")
                    .params(Ids.next("we"), merchantId).update();
        }
        for (int i = 0; i < 5; i++) {
            paid(5000);
        }
        List<String> ids = allIds("/v1/events?limit=2");
        assertThat(ids).hasSize(10);
        assertThat(ids.stream().distinct()).hasSize(5);
        db.sql("DELETE FROM webhook_deliveries WHERE event_id IN (SELECT id FROM events WHERE merchant_id = ?)")
                .param(merchantId).update();
    }

    @ParameterizedTest
    @ValueSource(strings = {"limit=0", "limit=101", "limit=many"})
    void badLimitIsRefused(String query) throws Exception {
        assertThat(get("/v1/payment_intents?" + query).code()).isEqualTo(400);
        assertThat(get("/v1/events?" + query).code()).isEqualTo(400);
    }

    @Test
    void cannotStartFromAnotherShopsItem() throws Exception {
        String id = paid(5000);
        String event = get("/v1/events").body().path(0).path("id").asString();
        newShop();
        assertThat(get("/v1/payment_intents?starting_after=" + id).code()).isEqualTo(404);
        assertThat(get("/v1/events?starting_after=" + event).code()).isEqualTo(404);
    }

    private List<String> allIds(String path) throws Exception {
        List<String> ids = new ArrayList<>();
        while (path != null) {
            var response = http.send(request(path).build(), BodyHandlers.ofString());
            json.readTree(response.body()).forEach(item -> ids.add(item.path("id").asString()));
            path = response.headers().firstValue("Link")
                    .map(link -> link.substring(link.indexOf("/v1/"), link.indexOf(">"))).orElse(null);
        }
        return ids;
    }
}
