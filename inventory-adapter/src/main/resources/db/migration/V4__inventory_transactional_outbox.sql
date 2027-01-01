-- Transactional outbox for Inventory domain events.
-- Domain writes must insert their corresponding outbox rows on the same JDBC
-- connection/transaction. Delivery is at-least-once; consumers deduplicate event_id.
CREATE TABLE IF NOT EXISTS inventory_outbox_events (
    tenant_id VARCHAR(80) NOT NULL,
    event_id UUID NOT NULL,
    aggregate_type VARCHAR(120) NOT NULL,
    aggregate_id VARCHAR(200) NOT NULL,
    event_type VARCHAR(200) NOT NULL,
    event_version INTEGER NOT NULL CHECK (event_version >= 1),
    payload JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    available_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ,
    lease_owner VARCHAR(200),
    lease_until TIMESTAMPTZ,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    last_error TEXT,
    PRIMARY KEY (tenant_id, event_id),
    CHECK ((lease_owner IS NULL) = (lease_until IS NULL))
);

CREATE INDEX IF NOT EXISTS ix_inventory_outbox_ready
    ON inventory_outbox_events (available_at, created_at, event_id)
    WHERE published_at IS NULL;

CREATE INDEX IF NOT EXISTS ix_inventory_outbox_tenant_aggregate
    ON inventory_outbox_events (tenant_id, aggregate_type, aggregate_id, created_at);
