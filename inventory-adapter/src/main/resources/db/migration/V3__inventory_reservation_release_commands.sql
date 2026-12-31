-- Durable idempotency receipts for reservation release commands.
-- A release key is bound to one reservation and committed atomically with its state transition.
CREATE TABLE IF NOT EXISTS inventory_reservation_release_commands (
    tenant_id VARCHAR(80) NOT NULL,
    command_scope VARCHAR(200) NOT NULL,
    command_key VARCHAR(200) NOT NULL,
    payload_fingerprint CHAR(64) NOT NULL,
    reservation_id VARCHAR(200) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, command_scope, command_key),
    FOREIGN KEY (tenant_id, reservation_id)
        REFERENCES inventory_reservations (tenant_id, reservation_id)
);
