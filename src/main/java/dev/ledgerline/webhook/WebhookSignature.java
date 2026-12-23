package dev.ledgerline.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** A stamp only we and the shop can make, in the form {@code t=<seconds>,v1=<hex>}. */
public final class WebhookSignature {
    public static final String HEADER = "Ledgerline-Signature";
    private static final Duration MAX_AGE = Duration.ofMinutes(5);
    private static final Pattern FORMAT = Pattern.compile("t=(\\d{1,12}),v1=([0-9a-f]{64})");

    private WebhookSignature() {}

    static String sign(String secret, Instant time, String body) {
        return "t=" + time.getEpochSecond() + ",v1=" + hmac(secret, time.getEpochSecond() + "." + body);
    }

    /** What the shop runs. Signing the time stops someone from resending an old event later. */
    public static boolean isValid(String secret, String header, String body, Instant now) {
        Matcher parts = FORMAT.matcher(header == null ? "" : header);
        if (!parts.matches()) {
            return false;
        }
        Instant time = Instant.ofEpochSecond(Long.parseLong(parts.group(1)));
        boolean recent = Duration.between(time, now).abs().compareTo(MAX_AGE) <= 0;
        // isEqual takes the same time for any mismatch, so timing gives nothing away.
        return recent && MessageDigest.isEqual(
                hmac(secret, parts.group(1) + "." + body).getBytes(StandardCharsets.UTF_8),
                parts.group(2).getBytes(StandardCharsets.UTF_8));
    }

    private static String hmac(String secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
