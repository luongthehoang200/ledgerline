package dev.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** The bank takes 0 to 200 ms per answer here, so asking one at a time is visibly slow. */
@TestPropertySource(properties = "ledgerline.fake-bank.max-delay=200ms")
class StuckPaymentTest extends ApiTest {

    /** Otherwise the stuck payments would slow down every later test that uses the resolver. */
    @AfterEach
    void unstick() {
        db.sql("UPDATE bank_operations SET outcome = 'DECLINED' WHERE outcome = 'PENDING'").update();
    }

    @Test
    void oldStuckPaymentsDoNotBlockNewerOnes() throws Exception {
        allAtOnce(120, () -> confirm(create(5000), "pm_card_never_answers"));
        String newer = create(5000);
        confirm(newer, "pm_card_reply_lost");

        for (int round = 0; round < 3; round++) {
            resolver.resolve(Duration.ZERO);
        }
        assertThat(get(newer).status()).isEqualTo("SUCCEEDED");
    }

    @Test
    void manyLostRepliesAreResolvedQuickly() throws Exception {
        allAtOnce(100, () -> confirm(create(5000), "pm_card_reply_lost"));
        Instant start = Instant.now();
        resolver.resolve(Duration.ZERO);
        Duration took = Duration.between(start, Instant.now());
        assertThat(count("outcome = 'PENDING'")).isZero();
        assertThat(took).isLessThan(Duration.ofSeconds(4)); // one at a time takes about 10 seconds
    }

    private long count(String condition) {
        return db.sql("SELECT count(*) FROM bank_operations WHERE " + condition).query(Long.class).single();
    }
}
