package dev.ledgerline;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

/** API keys and tokens are long and random, so we store only their SHA-256. */
public final class Secrets {
    private static final String PREFIX = "Bearer ";

    private Secrets() {}

    public static String hash(String secret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Hashes the secret in a header like "Bearer sk_test_ben". */
    public static Optional<String> hashFromHeader(String authorization) {
        return Optional.ofNullable(authorization)
                .filter(header -> header.startsWith(PREFIX))
                .map(header -> hash(header.substring(PREFIX.length())));
    }
}
