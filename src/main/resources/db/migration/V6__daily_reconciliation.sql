-- Lets us compare one day at a time with the bank.
-- The bank dates everything it does and tells us that date, so both sides agree on the day.
ALTER TABLE fake_bank.operations ADD COLUMN processed_at timestamptz NOT NULL DEFAULT now();
CREATE INDEX ON fake_bank.operations (processed_at);

ALTER TABLE bank_operations ADD COLUMN bank_processed_at timestamptz;  -- the bank's date
ALTER TABLE bank_operations ADD COLUMN settled_at timestamptz;         -- when we saved its answer
CREATE INDEX ON bank_operations (bank_processed_at);
CREATE INDEX ON bank_operations (settled_at);
CREATE INDEX ON ledger_transactions (created_at);
