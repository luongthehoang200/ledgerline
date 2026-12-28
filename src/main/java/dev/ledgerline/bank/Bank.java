package dev.ledgerline.bank;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** The outside bank. Calls can be slow, fail, or succeed without us hearing back. */
public interface Bank {

    /**
     * Sending the same reference again never repeats the operation; the bank
     * returns its original answer. That is what makes retrying safe.
     */
    Answer execute(Request request) throws BankTimeoutException;

    /** Everything the bank approved on one UTC day, in its own words. Used to check our records. */
    List<StatementLine> statement(LocalDate day);

    record Request(String reference, BankOperationKind kind, long amount, String currency, String paymentMethod) {}

    /** A null decline code means the bank approved. The time decides which day's statement it is on. */
    record Answer(String declineCode, Instant processedAt) {
        public boolean approved() {
            return declineCode == null;
        }
    }

    record StatementLine(String reference, BankOperationKind kind, long amount) {}

    /** No answer arrived. The operation may or may not have happened. */
    class BankTimeoutException extends Exception {}
}
