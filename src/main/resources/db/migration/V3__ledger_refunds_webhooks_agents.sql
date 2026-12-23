-- ---------- Ledger ----------
CREATE TABLE ledger_transactions (
    id         text PRIMARY KEY,
    kind       text NOT NULL CHECK (kind IN ('PAYMENT', 'REFUND')),
    intent_id  text NOT NULL REFERENCES payment_intents (id),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE ledger_entries (
    id             bigserial PRIMARY KEY,
    transaction_id text NOT NULL REFERENCES ledger_transactions (id),
    account        text NOT NULL,          -- 'bank', 'fees' or 'merchant:<id>'
    amount         bigint NOT NULL
);
CREATE INDEX ON ledger_entries (account);
CREATE INDEX ON ledger_entries (transaction_id);

-- Checked at commit, once all entries of the transaction are in.
CREATE FUNCTION ledger_must_balance() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (SELECT sum(amount) FROM ledger_entries WHERE transaction_id = NEW.transaction_id) <> 0 THEN
        RAISE EXCEPTION 'ledger transaction % does not total zero', NEW.transaction_id;
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER ledger_must_balance AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION ledger_must_balance();

CREATE FUNCTION ledger_is_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'the ledger is append-only; add a correcting transaction instead';
END $$;
CREATE TRIGGER append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON ledger_entries
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_is_append_only();
CREATE TRIGGER append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON ledger_transactions
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_is_append_only();

-- ---------- Refunds ----------
CREATE TABLE refunds (
    id                 text PRIMARY KEY,
    intent_id          text NOT NULL REFERENCES payment_intents (id),
    amount             bigint NOT NULL CHECK (amount > 0),
    status             text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    created_by_request text UNIQUE,
    created_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON refunds (intent_id);

ALTER TABLE bank_operations ADD COLUMN amount bigint;
UPDATE bank_operations o SET amount = i.amount FROM payment_intents i WHERE i.id = o.intent_id;
ALTER TABLE bank_operations ALTER COLUMN amount SET NOT NULL;
ALTER TABLE bank_operations ADD COLUMN refund_id text REFERENCES refunds (id);
ALTER TABLE bank_operations DROP CONSTRAINT bank_operations_kind_check;
ALTER TABLE bank_operations ADD CHECK (kind IN ('SALE', 'AUTHORIZE', 'CAPTURE', 'VOID', 'REFUND'));

-- Several partial refunds may be in progress at once; anything else may not.
DROP INDEX one_pending_operation_per_intent;
CREATE UNIQUE INDEX one_pending_operation_per_intent
    ON bank_operations (intent_id) WHERE outcome = 'PENDING' AND kind <> 'REFUND';

-- ---------- Webhooks ----------
CREATE TABLE webhook_endpoints (
    id          text PRIMARY KEY,
    merchant_id text NOT NULL REFERENCES merchants (id),
    url         text NOT NULL,
    secret      text NOT NULL,             -- stored readable because we must sign with it
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE events (
    id          text PRIMARY KEY,
    merchant_id text NOT NULL REFERENCES merchants (id),
    type        text NOT NULL,
    payload     text NOT NULL,             -- the exact bytes we sign and send
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON events (merchant_id, created_at);
CREATE TABLE webhook_deliveries (
    id              text PRIMARY KEY,
    event_id        text NOT NULL REFERENCES events (id),
    endpoint_id     text NOT NULL REFERENCES webhook_endpoints (id),
    status          text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'DELIVERED', 'DEAD')),
    attempts        int NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    last_result     text,
    UNIQUE (event_id, endpoint_id)
);
CREATE INDEX ON webhook_deliveries (next_attempt_at) WHERE status = 'PENDING';

-- ---------- AI agent payments ----------
CREATE TABLE wallets (
    id             text PRIMARY KEY,
    name           text NOT NULL,
    payment_method text NOT NULL,
    key_hash       text NOT NULL UNIQUE
);
CREATE TABLE agent_tokens (
    id           text PRIMARY KEY,
    wallet_id    text NOT NULL REFERENCES wallets (id),
    merchant_id  text NOT NULL REFERENCES merchants (id),   -- the only shop it works at
    secret_hash  text NOT NULL UNIQUE,
    currency     text NOT NULL,
    max_amount   bigint NOT NULL CHECK (max_amount > 0),
    used         bigint NOT NULL DEFAULT 0,
    ask_me_above bigint,                                    -- null means never ask
    expires_at   timestamptz NOT NULL,
    revoked_at   timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    CHECK (used BETWEEN 0 AND max_amount)                   -- last line of defense for the cap
);
CREATE TABLE agent_attempts (
    id         bigserial PRIMARY KEY,
    token_id   text NOT NULL REFERENCES agent_tokens (id),
    intent_id  text NOT NULL REFERENCES payment_intents (id),
    decision   text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE payment_intents ADD COLUMN agent_token_id text REFERENCES agent_tokens (id);
ALTER TABLE payment_intents DROP CONSTRAINT payment_intents_status_check;
ALTER TABLE payment_intents ADD CHECK (status IN
    ('REQUIRES_PAYMENT_METHOD', 'REQUIRES_ACTION', 'PROCESSING', 'REQUIRES_CAPTURE', 'SUCCEEDED', 'CANCELED'));
CREATE INDEX ON payment_intents (merchant_id, created_at);

-- ---------- Pay per request (HTTP 402) ----------
CREATE TABLE paid_access (
    intent_id  text PRIMARY KEY REFERENCES payment_intents (id),
    resource   text NOT NULL,
    proof      text NOT NULL,              -- shown only to the agent that paid
    expires_at timestamptz NOT NULL,
    used_at    timestamptz
);
