-- Orders are signed by the company's signature matrix. Until now the signature of any one approver was enough.
ALTER TABLE exchange.signing_evidence
    ADD COLUMN matrix_session_id UUID,
    ADD COLUMN matrix_revision BIGINT,
    ADD COLUMN test_approvals JSONB NOT NULL DEFAULT '[]';
ALTER TABLE exchange.signing_evidence ALTER COLUMN test_approvals DROP DEFAULT;

-- An order that never went to the bank must be signed again. Only the history proves that: a manual retry restarts
-- the attempts counter. The new revision separates the order from its old signing request in eSign.
CREATE TEMPORARY TABLE recalled ON COMMIT DROP AS
    SELECT o.order_id, o.state FROM exchange.orders o
    WHERE (o.state = 'READY' AND o.signing IS NOT NULL) OR o.state = 'AUTHORIZED'
       OR (o.state = 'QUEUED' AND NOT EXISTS (
            SELECT 1 FROM exchange.order_history h WHERE h.order_id = o.order_id AND h.operation = 'DISPATCH_STARTED'));
DELETE FROM exchange.dispatches WHERE order_id IN (SELECT order_id FROM recalled);
DELETE FROM exchange.signing_evidence WHERE order_id IN (SELECT order_id FROM recalled);
UPDATE exchange.orders SET state = 'READY', revision = revision + 1, signing = NULL, expected_value_date = NULL, updated_at = now()
    WHERE order_id IN (SELECT order_id FROM recalled);
INSERT INTO exchange.order_history (order_id, revision, from_state, to_state, operation, actor, code, occurred_at)
    SELECT r.order_id, o.revision, r.state, 'READY', 'SIGNATURE_RECALLED', 'exchange-upgrade', 'SIGNATURE_MATRIX_REQUIRED', o.updated_at
    FROM recalled r JOIN exchange.orders o USING (order_id);

-- The bank may already have the other orders, so they keep their evidence; only new evidence must come from the matrix.
UPDATE exchange.orders SET signing = signing - 'signer' WHERE signing ? 'signer';
ALTER TABLE exchange.signing_evidence
    ADD CONSTRAINT signing_evidence_matrix CHECK (matrix_session_id IS NOT NULL AND matrix_revision > 0) NOT VALID;
