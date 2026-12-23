package dev.ledgerline.webhook;

import dev.ledgerline.api.ApiException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Shops choose the URL we call, so one could point us at our own internal
 * systems. We only call public HTTPS addresses.
 *
 * <p>Known gap: DNS could change between this check and the connection. A real
 * deployment should also block private addresses at the network level.
 */
@Component
class WebhookUrls {
    private final boolean allowPrivate;

    WebhookUrls(@Value("${ledgerline.webhooks.allow-private}") boolean allowPrivate) {
        this.allowPrivate = allowPrivate;
    }

    void check(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw ApiException.badWebhookUrl("is not a valid URL");
        }
        boolean http = "http".equals(uri.getScheme());
        if (uri.getHost() == null || !(http || "https".equals(uri.getScheme()))) {
            throw ApiException.badWebhookUrl("must be an http or https URL");
        }
        if (allowPrivate) {
            return;
        }
        if (http) {
            throw ApiException.badWebhookUrl("must use https");
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(uri.getHost())) {
                if (!isPublic(address)) {
                    throw ApiException.badWebhookUrl("must not point to a private address");
                }
            }
        } catch (UnknownHostException e) {
            throw ApiException.badWebhookUrl("has an unknown host");
        }
    }

    private static boolean isPublic(InetAddress address) {
        byte[] bytes = address.getAddress();
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        boolean uniqueLocalV6 = bytes.length == 16 && (first & 0xfe) == 0xfc;
        boolean carrierNat = bytes.length == 4 && first == 100 && second >= 64 && second < 128;
        boolean thisNetwork = bytes.length == 4 && first == 0;
        return !(address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isAnyLocalAddress() || address.isMulticastAddress()
                || uniqueLocalV6 || carrierNat || thisNetwork);
    }
}
