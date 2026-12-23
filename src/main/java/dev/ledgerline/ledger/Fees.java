package dev.ledgerline.ledger;

/** Our fee: 2.9% + 30 cents, rounded to the nearest cent with halves going up. */
public final class Fees {
    private Fees() {}

    /** Whole-number math only. 2.9% is 29 out of 1000, and adding 500 first rounds halves up. */
    public static long on(long amount) {
        return (amount * 29 + 500) / 1000 + 30;
    }
}
