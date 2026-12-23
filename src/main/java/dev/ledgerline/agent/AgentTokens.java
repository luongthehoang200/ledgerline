package dev.ledgerline.agent;

import dev.ledgerline.Ids;
import dev.ledgerline.Secrets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL for wallets, agent tokens and the log of what agents tried. */
@Repository
public class AgentTokens {
    private final JdbcClient db;

    AgentTokens(JdbcClient db) {
        this.db = db;
    }

    public record Attempt(String tokenId, String paymentIntent, long amount, String shop, String decision,
            Instant createdAt) {}

    // --- Wallets: the person who owns the card ---

    public String createWallet(String name, String paymentMethod, String key) {
        String id = Ids.next("wal");
        db.sql("INSERT INTO wallets (id, name, payment_method, key_hash) VALUES (?, ?, ?, ?)")
                .params(id, name, paymentMethod, Secrets.hash(key)).update();
        return id;
    }

    public Optional<String> walletForHeader(String authorization) {
        return Secrets.hashFromHeader(authorization).flatMap(hash ->
                db.sql("SELECT id FROM wallets WHERE key_hash = ?").param(hash).query(String.class).optional());
    }

    String cardOf(String walletId) {
        return db.sql("SELECT payment_method FROM wallets WHERE id = ?").param(walletId).query(String.class).single();
    }

    // --- Tokens ---

    public AgentToken create(String walletId, String merchantId, String secret, String currency, long maxAmount,
            Long askMeAbove, Instant expiresAt) {
        String id = Ids.next("agt");
        db.sql("""
                INSERT INTO agent_tokens
                    (id, wallet_id, merchant_id, secret_hash, currency, max_amount, ask_me_above, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(id, walletId, merchantId, Secrets.hash(secret), currency, maxAmount, askMeAbove,
                        Timestamp.from(expiresAt)).update();
        return find(id).orElseThrow();
    }

    public Optional<String> idForHeader(String authorization) {
        return Secrets.hashFromHeader(authorization).flatMap(hash ->
                db.sql("SELECT id FROM agent_tokens WHERE secret_hash = ?").param(hash).query(String.class).optional());
    }

    public Optional<AgentToken> find(String id) {
        return db.sql("SELECT * FROM agent_tokens WHERE id = ?").param(id).query(AgentTokens::token).optional();
    }

    public List<AgentToken> ofWallet(String walletId) {
        return db.sql("SELECT * FROM agent_tokens WHERE wallet_id = ? ORDER BY created_at DESC LIMIT 50")
                .param(walletId).query(AgentTokens::token).list();
    }

    public boolean revoke(String walletId, String id) {
        return db.sql("UPDATE agent_tokens SET revoked_at = coalesce(revoked_at, now()) WHERE id = ? AND wallet_id = ?")
                .params(id, walletId).update() == 1;
    }

    /**
     * Checks every limit and uses up the amount in one statement. Two purchases
     * at the same moment cannot both take the last of the budget.
     */
    boolean spend(String id, String merchantId, String currency, long amount) {
        return db.sql("""
                UPDATE agent_tokens SET used = used + ?
                WHERE id = ? AND merchant_id = ? AND currency = ?
                  AND revoked_at IS NULL AND expires_at > now() AND used + ? <= max_amount""")
                .params(amount, id, merchantId, currency, amount).update() == 1;
    }

    /** Only when we are sure no money was taken: a decline or a released hold, never a timeout. */
    public void giveBack(String id, long amount) {
        db.sql("UPDATE agent_tokens SET used = used - ? WHERE id = ?").params(amount, id).update();
    }

    // --- Log ---

    void log(String tokenId, String intentId, String decision) {
        db.sql("INSERT INTO agent_attempts (token_id, intent_id, decision) VALUES (?, ?, ?)")
                .params(tokenId, intentId, decision).update();
    }

    public List<Attempt> attempts(String walletId) {
        return db.sql("""
                SELECT a.token_id, a.intent_id, i.amount, m.name AS shop, a.decision, a.created_at
                FROM agent_attempts a JOIN agent_tokens t ON t.id = a.token_id
                JOIN payment_intents i ON i.id = a.intent_id JOIN merchants m ON m.id = i.merchant_id
                WHERE t.wallet_id = ? ORDER BY a.id DESC LIMIT 50""")
                .param(walletId)
                .query((row, n) -> new Attempt(row.getString("token_id"), row.getString("intent_id"),
                        row.getLong("amount"), row.getString("shop"), row.getString("decision"),
                        row.getTimestamp("created_at").toInstant()))
                .list();
    }

    private static AgentToken token(ResultSet row, int n) throws SQLException {
        Timestamp revokedAt = row.getTimestamp("revoked_at");
        return new AgentToken(row.getString("id"), row.getString("wallet_id"), row.getString("merchant_id"),
                row.getString("currency"), row.getLong("max_amount"), row.getLong("used"),
                row.getObject("ask_me_above", Long.class), row.getTimestamp("expires_at").toInstant(),
                revokedAt == null ? null : revokedAt.toInstant());
    }
}
