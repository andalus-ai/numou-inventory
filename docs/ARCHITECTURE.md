# Inventory Architecture

## Bounded-context responsibility

Inventory is the authority for inventory-specific stock identity, immutable stock movements, stock balances, reservations, inventory policy, and product-to-inventory-item links. It is not the canonical Product catalog, Warehouse Management System, Procurement, Fulfillment, Logistics, or Accounting context.

- Product owns canonical product identity and catalog master data.
- Inventory owns the stock ledger and reservation state.
- Warehouse owns facilities, storage topology, bins, and physical work execution.
- Procurement owns supplier sourcing and purchase commitments; an order is not a stock receipt.
- Fulfillment owns demand allocation orchestration and fulfillment lifecycle.
- Logistics owns transport and delivery execution.
- Finance/Accounting owns financial ledgers and accounting postings.

## Hexagonal module structure

`inventory-domain` contains domain entities, value objects, and policies. It must remain framework- and persistence-independent.

`inventory-application` contains use cases and orchestration. It depends on domain types and outbound ports, never on concrete persistence adapters.

`inventory-spi` defines outbound persistence and integration contracts. Contracts must express tenant scope and transactional/idempotent behavior explicitly.

`inventory-adapter` implements persistence and runtime integration. PostgreSQL writes use transactions and tenant predicates; the in-memory adapter is for deterministic tests, not production persistence.

Dependency direction:

```text
inventory-adapter ──implements──> inventory-spi <── inventory-application
                                      │                    │
                                      └──────────────> inventory-domain
inventory-application ────────────────────────────────> inventory-domain
```

## Existing behavior preserved in this extraction

- Append-only stock movement records and movement-derived balance calculation.
- Tenant-bound PostgreSQL repository instances with tenant predicates.
- Stock locks to serialize competing stock-affecting operations.
- Sorted lock acquisition for multi-warehouse transfer operations.
- Durable command receipts and payload fingerprints for idempotent movement commands.
- Reservation creation, release, expiry, and reserved issue transitions.
- Reserved issue movement and reservation commitment in one adapter transaction.
- Product identity link contracts and persistence.
- Existing Flyway V1/V2 history and source tests.

## Warehouse boundary and compatibility migration

Warehouse is a separate bounded context and owns warehouse master data, facilities, sites, physical topology, bins, and physical execution. Inventory owns stock ledger identity, movements, balances, reservations, and inventory policy.

The existing `Warehouse` aggregate and `StorageLocation` hierarchy are retained only as deprecated compatibility models. The `registerWarehouse` operations on the Inventory application service and repository port are also deprecated. They remain callable during consumer migration; they are not the intended integration contract.

Inventory keeps `WarehouseId` and optional `StorageLocationId` as opaque external references. These identifiers may be stored on movements, stock locks, and reservations because Inventory must partition stock by physical custody/placement. Inventory must not create, rename, validate hierarchy, or otherwise become authoritative for the referenced Warehouse/location records. In particular, it must not import Warehouse domain aggregates or share persistence tables with the Warehouse service.

### Expand / migrate / contract sequence

1. **Expand:** Keep the current ID columns and `inventory_warehouses` table unchanged. Publish Warehouse-owned APIs/events that provide stable tenant-scoped warehouse and location identifiers. No destructive migration is allowed in this phase.
2. **Migrate:** Move warehouse master-data writes and reads to `numou-warehouse`. Update every Supply Chain, Warehouse, and application consumer to use the Warehouse contract, passing only opaque IDs into Inventory commands. Reconcile existing `inventory_warehouses` rows against Warehouse-owned records per tenant.
3. **Observe:** Verify no consumer calls Inventory `registerWarehouse`; compare per-tenant ID mappings and confirm stock movements/reservations resolve to valid Warehouse-owned identifiers. Keep compatibility reads available while discrepancies are resolved.
4. **Contract:** In a separately reviewed release, remove deprecated registration APIs and the legacy `Warehouse` aggregate. Drop `inventory_warehouses` only after consumer migration, reconciliation, rollback planning, and production evidence are complete. Keep opaque ID value objects and persisted ID columns.

The current extraction does not yet implement this cutover. Deprecation is an explicit migration signal, not proof that consumers have migrated.

## Correctness constraints

- Tenant identity must be explicit at every application boundary and enforced in adapter predicates/constraints.
- Idempotency keys are tenant-scoped and bound to command payloads.
- Stock-affecting commands must serialize against the same stock identity.
- Reservations must not oversell available stock under concurrent requests.
- Movement history is immutable; corrections use compensating movements.
- Transfer legs must commit atomically and share a stable transfer identity.
- External events must be published only after commit through an outbox; the current migrated source does not yet establish a complete outbox implementation.
- Time is supplied through an injectable `Clock` in the application service and both persistence adapters. Compatibility constructors default to UTC system time; production composition should inject a shared clock. A fixed-clock application test verifies movement timestamps.

## Verification status

The source implementation and tests are copied, but this PR does not claim a successful standalone Maven build or PostgreSQL integration run. Those checks must be run in CI before merge.


## Transactional outbox rollout

The V4 outbox schema and `InventoryOutbox` SPI are introduced as a staged foundation. See [OUTBOX.md](OUTBOX.md) for delivery guarantees and rollout requirements. This is not production-complete until all stock mutation paths append versioned events on the same JDBC transaction and a PostgreSQL relay implements lease/acknowledge/retry with multi-worker integration tests.
