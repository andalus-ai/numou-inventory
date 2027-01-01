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

`InventoryOutbox` defines tenant-scoped lease, acknowledge, and retry operations.  `PostgresInventoryOutbox` uses one atomic `UPDATE ... FROM` statement with a `FOR UPDATE SKIP LOCKED` candidate set to claim a bounded batch. Expired leases are reclaimable, and every query is tenant-scoped. Acknowledge requires the same worker and a lease that is still valid at the supplied publication time; retry requires the same worker and a lease that has not expired according to the database clock. Both operations fail closed when exactly one owned row is not updated. Retry clears the lease and records a bounded, control-character-sanitized diagnostic.

## Required write-side invariant

The schema and SPI are only the foundation. Before production enablement, every stock-affecting write path must append its versioned event using the *same JDBC connection* as the state change:
- receipt / issue / transfer movements;
- reservation creation / release / expiry;
- reserved issue and reservation commitment.

Do not publish directly from application services before commit. Do not treat a successful outbox insert as proof of downstream delivery.

## Event evolution

Event names and payloads are versioned contracts. Consumers must tolerate unknown fields and deduplicate by event ID. Breaking payload changes require a new event version and an explicit compatibility/migration plan. Never include secrets or unnecessary personal data in event payloads.

## Rollout status

The schema, SPI, PostgreSQL lease/acknowledge/retry adapter, and Testcontainers lifecycle tests are now present. The outbox is still not production-complete: inventory mutation paths do not yet append event rows in the same JDBC transaction, there is no publisher/transport integration, and retry backoff/dead-letter policy remains the responsibility of the hosting relay. Do not enable downstream integration until write-side atomicity and end-to-end delivery are implemented and verified.
