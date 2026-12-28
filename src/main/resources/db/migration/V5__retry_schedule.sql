-- When to ask the bank again about an operation it has not answered.
ALTER TABLE bank_operations ADD COLUMN retries int NOT NULL DEFAULT 0;
ALTER TABLE bank_operations ADD COLUMN next_retry_at timestamptz NOT NULL DEFAULT now();
CREATE INDEX ON bank_operations (next_retry_at) WHERE outcome = 'PENDING';
