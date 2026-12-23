package dev.ledgerline.webhook;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebhookUrlsTest {
    private final WebhookUrls urls = new WebhookUrls(false);

    @ParameterizedTest
    @ValueSource(strings = {
        "https://localhost/x", "https://127.0.0.1/x", "https://10.0.0.5/x", "https://192.168.1.1/x",
        "https://169.254.169.254/latest/meta-data", "https://100.64.0.1/x", "https://0.0.0.0/x",
        "https://[::1]/x", "https://[fd00::1]/x", "http://93.184.215.14/x", "file:///etc/passwd", "nonsense", "https://"})
    void refusesAnythingThatIsNotPublicHttps(String url) {
        assertThatThrownBy(() -> urls.check(url)).hasMessageStartingWith("The webhook URL");
    }

    @Test
    void allowsPublicHttps() {
        assertThatCode(() -> urls.check("https://93.184.215.14/hook")).doesNotThrowAnyException();
    }
}
