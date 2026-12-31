-- An order whose bank answer was lost may have been taken. It is not FAILED: lookups go on until the bank decides.
ALTER TABLE exchange.orders DROP CONSTRAINT orders_state_check;
ALTER TABLE exchange.orders ADD CONSTRAINT orders_state_check CHECK (state IN
    ('DRAFT','READY','AUTHORIZED','QUEUED','SENDING','OUTCOME_UNKNOWN','IN_BANK','EXECUTED','REJECTED','FAILED','CANCELLED'));

-- Set before the bank is called: from then on only the bank can say that it did not take the order.
ALTER TABLE exchange.dispatches ADD COLUMN submitted BOOLEAN NOT NULL DEFAULT FALSE;
-- Attempts are reset by a manual retry, so the history tells what was sent.
UPDATE exchange.dispatches d SET submitted = TRUE
    WHERE d.attempts > 0 OR EXISTS (SELECT 1 FROM exchange.order_history h WHERE h.order_id = d.order_id AND h.operation = 'DISPATCH_STARTED');

-- Orders that earlier versions gave up on without an answer.
CREATE TEMPORARY TABLE unresolved ON COMMIT DROP AS
    SELECT o.order_id FROM exchange.orders o JOIN exchange.dispatches d USING (order_id)
    WHERE o.state = 'FAILED' AND o.failure_code = 'DISPATCH_ATTEMPTS_EXHAUSTED' AND d.submitted;
UPDATE exchange.orders SET state = 'OUTCOME_UNKNOWN', failure_code = NULL, revision = revision + 1, updated_at = now()
    WHERE order_id IN (SELECT order_id FROM unresolved);
UPDATE exchange.dispatches SET state = 'PENDING', available_at = now(), lease_token = NULL, lease_until = NULL
    WHERE order_id IN (SELECT order_id FROM unresolved);
INSERT INTO exchange.order_history (order_id, revision, from_state, to_state, operation, actor, code, occurred_at)
    SELECT o.order_id, o.revision, 'FAILED', o.state, 'DISPATCH_UNKNOWN', 'exchange-upgrade', 'BANK_OUTCOME_UNKNOWN', o.updated_at
    FROM exchange.orders o JOIN unresolved USING (order_id);
-- For the staff who chase these orders with the bank.
CREATE INDEX orders_unknown_outcome ON exchange.orders (updated_at) WHERE state = 'OUTCOME_UNKNOWN';
