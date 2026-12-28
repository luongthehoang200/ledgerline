package dev.ledgerline.ledger;

import dev.ledgerline.bank.Bank;
import dev.ledgerline.bank.Bank.StatementLine;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Compares our records with the bank's statement, one day at a time, and lists
 * everything that disagrees. Days are in UTC and follow the bank's own dates.
 */
@Service
public class Reconciliation {
    private static final Logger log = LoggerFactory.getLogger(Reconciliation.class);

    private final JdbcClient db;
    private final Bank bank;

    Reconciliation(JdbcClient db, Bank bank) {
        this.db = db;
        this.bank = bank;
    }

    /** Problem is a sentence a person can act on. Reference is null for a whole day's total. */
    public record Difference(String reference, String problem) {}

    private record OurOperation(String reference, long amount, String outcome) {}

    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT1H")
    void check() {
        recentDifferences().forEach(difference -> log.error("Reconciliation: {}", difference));
    }

    /**
     * Checks today, yesterday, and any older day that changed since yesterday. A
     * day changes late when the bank's answer took days to reach us.
     */
    public List<Difference> recentDifferences() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate yesterday = today.minusDays(1);
        Set<LocalDate> days = new TreeSet<>(List.of(yesterday, today));
        days.addAll(db.sql("""
                SELECT DISTINCT (bank_processed_at AT TIME ZONE 'UTC')::date
                FROM bank_operations WHERE settled_at >= ?""")
                .param(startOf(yesterday)).query(LocalDate.class).list());

        List<Difference> found = new ArrayList<>();
        days.forEach(day -> found.addAll(differencesWithBank(day)));
        for (LocalDate day : List.of(yesterday, today)) {
            found.addAll(differencesWithLedger(day));
        }
        return found;
    }

    /** Operations still waiting for the bank's answer are skipped; the resolver handles those. */
    private List<Difference> differencesWithBank(LocalDate day) {
        // Read the statement first: anything on it was saved by us earlier, so it must be in our records.
        List<StatementLine> statement = bank.statement(day);
        Map<String, OurOperation> approved = new HashMap<>();
        db.sql("""
                SELECT id AS reference, amount, outcome FROM bank_operations
                WHERE outcome = 'APPROVED' AND bank_processed_at >= ? AND bank_processed_at < ?""")
                .params(startOf(day), startOf(day.plusDays(1)))
                .query(OurOperation.class).list()
                .forEach(operation -> approved.put(operation.reference(), operation));

        List<Difference> found = new ArrayList<>();
        for (StatementLine line : statement) {
            OurOperation operation = approved.remove(line.reference());
            if (operation == null) {
                operation = find(line.reference());
            }
            if (operation == null) {
                found.add(new Difference(line.reference(), "The bank has it, we do not"));
            } else if (operation.outcome().equals("DECLINED")) {
                found.add(new Difference(line.reference(), "The bank approved it, we recorded a decline"));
            } else if (operation.amount() != line.amount()) {
                found.add(new Difference(line.reference(),
                        "We recorded %d cents, the bank %d".formatted(operation.amount(), line.amount())));
            }
        }
        if (!approved.isEmpty()) {
            // Look again, because these may have been approved after we read the statement.
            Set<String> onStatement = new HashSet<>();
            bank.statement(day).forEach(line -> onStatement.add(line.reference()));
            approved.keySet().stream().filter(reference -> !onStatement.contains(reference))
                    .forEach(reference -> found.add(
                            new Difference(reference, "We recorded an approval, the bank has none")));
        }
        return found;
    }

    /**
     * An operation and its ledger entries are saved in one transaction, so they
     * carry the same time and must add up to the same total for the day.
     */
    private List<Difference> differencesWithLedger(LocalDate day) {
        record Totals(long operations, long ledger) {}
        Totals totals = db.sql("""
                SELECT (SELECT coalesce(sum(CASE WHEN kind = 'REFUND' THEN -amount ELSE amount END), 0)
                        FROM bank_operations
                        WHERE outcome = 'APPROVED' AND kind IN ('SALE', 'CAPTURE', 'REFUND')
                          AND settled_at >= :start AND settled_at < :end) AS operations,
                       (SELECT coalesce(-sum(e.amount), 0)
                        FROM ledger_transactions t JOIN ledger_entries e ON e.transaction_id = t.id
                        WHERE e.account = 'bank' AND t.created_at >= :start AND t.created_at < :end) AS ledger""")
                .param("start", startOf(day)).param("end", startOf(day.plusDays(1)))
                .query(Totals.class).single();
        return totals.operations() == totals.ledger() ? List.of() : List.of(new Difference(null,
                "On %s our ledger says %d cents were collected, our bank operations say %d"
                        .formatted(day, totals.ledger(), totals.operations())));
    }

    private OurOperation find(String reference) {
        return db.sql("SELECT id AS reference, amount, outcome FROM bank_operations WHERE id = ?")
                .param(reference).query(OurOperation.class).optional().orElse(null);
    }

    private static OffsetDateTime startOf(LocalDate day) {
        return day.atStartOfDay().atOffset(ZoneOffset.UTC);
    }
}
