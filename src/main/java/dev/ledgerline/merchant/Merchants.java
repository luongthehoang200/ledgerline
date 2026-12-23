package dev.ledgerline.merchant;

import dev.ledgerline.Ids;
import dev.ledgerline.Secrets;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Shops that accept payments through us. Each one proves who it is with an API key. */
@Repository
public class Merchants {
    private final JdbcClient db;

    public Merchants(JdbcClient db) {
        this.db = db;
    }

    public String create(String name, String apiKey) {
        String id = Ids.next("mer");
        db.sql("INSERT INTO merchants (id, name, api_key_hash) VALUES (?, ?, ?)")
                .params(id, name, Secrets.hash(apiKey)).update();
        return id;
    }

    /** Finds the shop from its Authorization header. */
    public Optional<String> idForHeader(String authorization) {
        return Secrets.hashFromHeader(authorization).flatMap(hash ->
                db.sql("SELECT id FROM merchants WHERE api_key_hash = ?").param(hash).query(String.class).optional());
    }

    public Optional<String> name(String id) {
        return db.sql("SELECT name FROM merchants WHERE id = ?").param(id).query(String.class).optional();
    }
}
