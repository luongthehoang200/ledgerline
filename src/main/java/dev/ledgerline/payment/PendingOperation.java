package dev.ledgerline.payment;

import dev.ledgerline.bank.Bank;

/** Something saved in our database that the bank has not answered yet. */
public record PendingOperation(String intentId, String refundId, Bank.Request request) {}
