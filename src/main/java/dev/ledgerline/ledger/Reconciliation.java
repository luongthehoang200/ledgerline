package dev.ledgerline.ledger;

import dev.ledgerline.bank.Bank;
import dev.ledgerline.bank.Bank.StatementLine;
import dev.ledgerline.bank.BankOperationKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Compares our records with the bank's statement and lists everything that disagrees. */
@Service
public class Reconciliation {
    private static final Logger log = LoggerFactory.getLogger(Reconciliation.class);

    private final JdbcClient db;
    private final Bank bank;
    private final Ledger ledger;

    Reconciliation(JdbcClient db, Bank bank, Ledger ledger) {
        this.db = db;
        this.bank = bank;
        this.ledger = ledger;
    }

    /** Difference is a sentence a person can act on. Reference is null for the overall total. */
    public record Difference(String reference, String problem) {}

    private record OurOperation(String reference, String kind, long amount, String outcome) {}

    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT1H")
    void check() {
        differences().forEach(difference -> log.error("Reconciliation: {}", difference));
    }

    /** Operations still waiting for the bank's answer are skipped; the resolver handles those. */
    public List<Difference> differences() {
        // Read the statement first: anything on it was saved by us earlier, so it must be in our records.
        List<StatementLine> statement = bank.statement();
        Map<String, OurOperation> ours = new HashMap<>();
        db.sql("SELECT id AS reference, kind, amount, outcome FROM bank_operations")
                .query(OurOperation.class).list().forEach(operation -> ours.put(operation.reference(), operation));
        long ledgerTotal = ledger.collectedByBank();

        List<Difference> found = new ArrayList<>();
        long bankTotal = 0;
        boolean anyPending = false;
        for (StatementLine line : statement) {
            bankTotal += effect(line.kind(), line.amount());
            OurOperation operation = ours.remove(line.reference());
            if (operation == null) {
                found.add(new Difference(line.reference(), "The bank has it, we do not"));
            } else if (operation.outcome().equals("PENDING")) {
                anyPending = true;
            } else if (operation.outcome().equals("DECLINED")) {
                found.add(new Difference(line.reference(), "The bank approved it, we recorded a decline"));
            } else if (operation.amount() != line.amount()) {
                found.add(new Difference(line.reference(),
                        "We recorded %d cents, the bank %d".formatted(operation.amount(), line.amount())));
            }
        }
        for (OurOperation operation : ours.values()) {
            if (operation.outcome().equals("APPROVED") && !onStatement(operation.reference())) {
                found.add(new Difference(operation.reference(), "We recorded an approval, the bank has none"));
            }
        }
        if (!anyPending && found.isEmpty() && bankTotal != ledgerTotal && bankTotal == statementTotal()) {
            found.add(new Difference(null,
                    "Our ledger says %d cents were collected, the bank says %d".formatted(ledgerTotal, bankTotal)));
        }
        return found;
    }

    /** Looks again, because the payment may have finished while we were comparing. */
    private boolean onStatement(String reference) {
        return bank.statement().stream().anyMatch(line -> line.reference().equals(reference));
    }

    private long statementTotal() {
        return bank.statement().stream().mapToLong(line -> effect(line.kind(), line.amount())).sum();
    }

    private static long effect(BankOperationKind kind, long amount) {
        if (kind.takesMoney()) {
            return amount;
        }
        return kind == BankOperationKind.REFUND ? -amount : 0;
    }
}
