package dev.ledgerline;

import java.security.SecureRandom;
import java.util.HexFormat;

/** Random ids with a readable prefix, e.g. pi_3f9a... for a payment intent. */
public final class Ids {
    private static final SecureRandom RANDOM = new SecureRandom();

    private Ids() {}

    public static String next(String prefix) {
        byte[] bytes = new byte[12];
        RANDOM.nextBytes(bytes);
        return prefix + "_" + HexFormat.of().formatHex(bytes);
    }
}
