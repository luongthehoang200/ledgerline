-- True once this request's work on a payment is saved, so rerunning it after a crash does not repeat the work.
ALTER TABLE idempotency_keys ADD COLUMN work_saved boolean NOT NULL DEFAULT false;

-- A proof's time now runs from when the bank's approval was saved, not from when the price was quoted.
ALTER TABLE paid_access DROP COLUMN expires_at;
CREATE INDEX ON bank_operations (intent_id);
