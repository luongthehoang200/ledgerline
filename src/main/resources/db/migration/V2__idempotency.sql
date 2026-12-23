CREATE TABLE idempotency_keys (
    id            text NOT NULL UNIQUE,
    merchant_id   text NOT NULL REFERENCES merchants (id),
    key           text NOT NULL,          -- chosen by the shop
    fingerprint   text NOT NULL,          -- hash of the request, to spot a reused key
    response_code int,                    -- null while the request is still running
    response_body text,
    started_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (merchant_id, key)        -- only one row per shop and key, ever
);

-- Which keyed request created this payment. Unique, so rerunning a crashed
-- request finds the payment it already made instead of making another.
ALTER TABLE payment_intents ADD COLUMN created_by_request text UNIQUE;
