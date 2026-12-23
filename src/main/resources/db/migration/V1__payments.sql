CREATE TABLE merchants (
    id           text PRIMARY KEY,
    name         text NOT NULL,
    api_key_hash text NOT NULL UNIQUE,   -- SHA-256; the key itself is never stored
    created_at   timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE payment_intents (
    id             text PRIMARY KEY,
    merchant_id    text NOT NULL REFERENCES merchants (id),
    amount         bigint NOT NULL CHECK (amount > 0),   -- cents, never decimals
    currency       text NOT NULL,
    capture_method text NOT NULL CHECK (capture_method IN ('AUTOMATIC', 'MANUAL')),
    status         text NOT NULL CHECK (status IN
        ('REQUIRES_PAYMENT_METHOD', 'PROCESSING', 'REQUIRES_CAPTURE', 'SUCCEEDED', 'CANCELED')),
    payment_method text,
    last_error     text,
    created_at     timestamptz NOT NULL DEFAULT now()
);

-- One row per thing we ask the bank to do, written BEFORE we ask.
CREATE TABLE bank_operations (
    id         text PRIMARY KEY,         -- also the reference we send to the bank
    intent_id  text NOT NULL REFERENCES payment_intents (id),
    kind       text NOT NULL CHECK (kind IN ('SALE', 'AUTHORIZE', 'CAPTURE', 'VOID')),
    outcome    text NOT NULL DEFAULT 'PENDING' CHECK (outcome IN ('PENDING', 'APPROVED', 'DECLINED')),
    created_at timestamptz NOT NULL DEFAULT now()
);

-- The database itself refuses two unfinished bank operations on one payment.
CREATE UNIQUE INDEX one_pending_operation_per_intent
    ON bank_operations (intent_id) WHERE outcome = 'PENDING';

-- The fake bank's own records. Only FakeBank may touch this schema.
CREATE SCHEMA fake_bank;
CREATE TABLE fake_bank.operations (
    reference      text PRIMARY KEY,
    kind           text NOT NULL,
    amount         bigint NOT NULL,
    payment_method text NOT NULL,
    decline_code   text                  -- null means approved
);
CREATE TABLE fake_bank.dropped_requests (reference text PRIMARY KEY);
