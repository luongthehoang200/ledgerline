-- Keeps the backlog metrics fast however long the history gets.
CREATE INDEX ON bank_operations (created_at) WHERE outcome = 'PENDING';
CREATE INDEX ON webhook_deliveries (id) WHERE status = 'DEAD';
