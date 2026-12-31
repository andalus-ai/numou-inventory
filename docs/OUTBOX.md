# Inventory Transactional Outbox

## Delivery guarantee

Inventory integration events use a transactional outbox. A stock mutation and its event rows must be committed in the same database transaction. A relay publishes committed rows asynchronously. Delivery is **at-least-once**, not exactly-once; every consumer must deduplicate by the stable event UUID.

## Persistence model

Flyway V4 introduces `inventory_outbox_events` with:
- explicit tenant ownership;
- aggregate type and identifier;
- versioned event type and JSON payload;
- occurrence/creation/availability timestamps;
- worker lease owner and expiry;
- attempt count, publication timestamp, and last error.

The partial ready index supports polling without indexing already-published rows. Tenant/aggregate indexing supports audit and ordered aggregate inspection.

## Relay contract

`InventoryOutbox` defines tenant-scoped lease, acknowledge, and retry operations. PostgreSQL implementation must use short transactions and `FOR UPDATE SKIP LOCKED` to coordinate multiple workers. Acknowledge/retry must verify the lease owner so one worker cannot complete another worker's claim.

## Required write-side invariant

The schema and SPI are only the foundation. Before production enablement, every stock-affecting write path must append its versioned event using the *same JDBC connection* as the state change:
- receipt / issue / transfer movements;
- reservation creation / release / expiry;
- reserved issue and reservation commitment.

Do not publish directly from application services before commit. Do not treat a successful outbox insert as proof of downstream delivery.

## Event evolution

Event names and payloads are versioned contracts. Consumers must tolerate unknown fields and deduplicate by event ID. Breaking payload changes require a new event version and an explicit compatibility/migration plan. Never include secrets or unnecessary personal data in event payloads.

## Rollout status

This change establishes the schema and SPI contract only. PostgreSQL relay implementation, same-transaction event insertion for every write path, retry/backoff policy, and integration tests are follow-up work. It is not yet a complete production outbox.
