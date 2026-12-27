CREATE TABLE exchange.orders (
    order_id UUID PRIMARY KEY DEFAULT uuidv7(),
    client_id UUID NOT NULL,
    created_by UUID NOT NULL,
    deal_type VARCHAR(8) NOT NULL CHECK (deal_type IN ('BUY','SELL','CONVERT')),
    document_number VARCHAR(32) NOT NULL,
    terms JSONB NOT NULL,
    state VARCHAR(16) NOT NULL CHECK (state IN ('DRAFT','READY','AUTHORIZED','QUEUED','SENDING','IN_BANK','EXECUTED','REJECTED','FAILED','CANCELLED')),
    revision BIGINT NOT NULL CHECK (revision > 0),
    -- Exact signed bytes; never rebuilt from terms.
    signed_content BYTEA,
    content_hash VARCHAR(64) CHECK (content_hash ~ '^[0-9a-f]{64}$'),
    debit_iban VARCHAR(34),
    credit_iban VARCHAR(34),
    indication JSONB,
    signing JSONB,
    expected_value_date DATE,
    bank_order_id VARCHAR(255),
    execution JSONB,
    failure_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CHECK ((signed_content IS NULL) = (content_hash IS NULL)),
    CHECK (state IN ('DRAFT','CANCELLED') OR signed_content IS NOT NULL),
    CHECK (state NOT IN ('IN_BANK','EXECUTED','REJECTED') OR bank_order_id IS NOT NULL),
    CHECK ((state = 'EXECUTED') = (execution IS NOT NULL)),
    CHECK ((state IN ('REJECTED','FAILED')) = (failure_code IS NOT NULL))
);
CREATE INDEX orders_client ON exchange.orders (client_id, order_id DESC);
-- A number can be used again only after the earlier order certainly ended without an exchange.
-- After exhausted attempts the bank may still have the order, so its number stays taken.
CREATE UNIQUE INDEX orders_document_number ON exchange.orders (client_id, document_number)
    WHERE state NOT IN ('CANCELLED','REJECTED') AND (state <> 'FAILED' OR failure_code = 'DISPATCH_ATTEMPTS_EXHAUSTED');

CREATE TABLE exchange.order_history (
    history_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES exchange.orders,
    revision BIGINT NOT NULL,
    from_state VARCHAR(16),
    to_state VARCHAR(16) NOT NULL,
    operation VARCHAR(32) NOT NULL,
    actor VARCHAR(255) NOT NULL,
    code VARCHAR(64),
    occurred_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX order_history_order ON exchange.order_history (order_id, history_id);

CREATE TABLE exchange.signing_evidence (
    order_id UUID PRIMARY KEY REFERENCES exchange.orders,
    request_id UUID NOT NULL UNIQUE,
    signed_content BYTEA NOT NULL,
    signing_hash VARCHAR(64) NOT NULL CHECK (signing_hash ~ '^[0-9a-f]{64}$'),
    signatures JSONB NOT NULL,
    test_signing BOOLEAN NOT NULL
);

CREATE TABLE exchange.request_receipts (
    client_id UUID NOT NULL,
    principal VARCHAR(64) NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    order_id UUID NOT NULL REFERENCES exchange.orders,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (client_id, principal, request_key)
);

CREATE TABLE exchange.dispatches (
    order_id UUID PRIMARY KEY REFERENCES exchange.orders,
    state VARCHAR(8) NOT NULL CHECK (state IN ('PENDING','LEASED','DONE')),
    attempts INTEGER NOT NULL CHECK (attempts >= 0),
    available_at TIMESTAMPTZ NOT NULL,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    CHECK ((state = 'LEASED') = (lease_token IS NOT NULL AND lease_until IS NOT NULL))
);
CREATE INDEX dispatches_due ON exchange.dispatches (available_at) WHERE state <> 'DONE';

-- Read and written by ua.obs.messaging.AuditOutboxStore.
CREATE TABLE exchange.audit_outbox (
    sequence BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    partition_key VARCHAR(200) NOT NULL,
    payload TEXT NOT NULL CHECK (octet_length(payload) <= 65536),
    state VARCHAR(12) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','LEASED','PUBLISHED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    available_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    lease_owner UUID,
    lease_until TIMESTAMPTZ,
    published_at TIMESTAMPTZ,
    CHECK ((state = 'LEASED') = (lease_owner IS NOT NULL AND lease_until IS NOT NULL)),
    CHECK ((state = 'PUBLISHED') = (published_at IS NOT NULL))
);
CREATE INDEX audit_outbox_due ON exchange.audit_outbox (available_at,sequence) WHERE state <> 'PUBLISHED';
CREATE INDEX audit_outbox_key ON exchange.audit_outbox (partition_key,sequence) WHERE state <> 'PUBLISHED';
