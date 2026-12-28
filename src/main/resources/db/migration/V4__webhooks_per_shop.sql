-- Finds the next events for one shop without reading the backlog of the others.
CREATE INDEX ON webhook_deliveries (endpoint_id, next_attempt_at) WHERE status = 'PENDING';
