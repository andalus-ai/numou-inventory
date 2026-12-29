# Inventory Extraction Plan

## Status
Implementation migration is staged on `feat/extract-inventory-implementation`. The 54 non-POM source files are present byte-for-byte in the destination; the five Maven POMs are destination-adapted. The source remains authoritative until architecture boundary cleanup, standalone build, tests, consumer migration and data cutover are verified.
The destination repository now contains a copy of all 59 files currently under `numou-supply-chain/inventory/`, including all four Maven modules, production sources, existing tests, adapter documentation, and both Flyway migrations. A source/destination tree comparison was used to confirm there are no remaining files from that source subtree missing in the destination.

This is a copy-first extraction only. The source remains unchanged and consumers have not been migrated. No Maven build, unit test suite, PostgreSQL integration test, or migration replay has been executed in this environment; compilation and runtime compatibility remain unverified.

The extraction branch is `feat/complete-inventory-domain-extraction`; draft PR #1 tracks the work.

## Source-to-destination migration
| Source area | Destination | Decision |
|---|---|---|
| inventory-domain | inventory-domain | All current domain types and tests copied |
| inventory-spi | inventory-spi | All current ports, product integration contracts and tests copied |
| inventory-application | inventory-application | Both current services and tests copied |
| inventory-adapter | inventory-adapter | Memory/PostgreSQL adapters, tests, adapter README and Flyway V1/V2 copied |
| Warehouse aggregate and facility topology | numou-warehouse | Transitional copies remain in Inventory for source compatibility; transfer ownership through compatible IDs/contracts |
| StorageLocation hierarchy and physical bins | numou-warehouse | Transitional copies remain in Inventory; Inventory should ultimately retain location references only |
| Stock movement ledger | Inventory | Canonical immutable stock history |
| Stock balances/projections | Inventory | Derived from movements and reservations |
| Inventory reservations | Inventory | Canonical reservation state and concurrency control |
| Inventory valuation facts | Inventory + Finance contract | Inventory facts; Finance accounting ownership |

## Required gates

### Gate 1 — complete inventory
- Enumerate source files, packages, public types, Maven coordinates and transitive dependencies.
- Enumerate consumers across Numou repositories: direct imports, events and database access.
- Enumerate Flyway migrations, tables, indexes, constraints and data ownership.
- Classify each item as migrate, compatibility facade, transfer, or remove with evidence.

### Gate 2 — architecture and correctness
- Domain has no framework, transport or persistence dependency.
- Application uses explicit ports and transaction/unit-of-work boundary.
- Tenant scope is explicit in every command/query and enforced by adapter predicates and database constraints.
- Stock issue, transfer, reservation, release and commit are safe under concurrency.
- Idempotency records and outbox events commit atomically with stock effects.
- Movement history is immutable; corrections are compensating movements.
- Balance projection can be rebuilt and reconciled against ledger history.
- Quantity/UOM conversions are explicit and never silently mix incompatible units.

### Gate 3 — compatibility and data migration
- Preserve schema and Flyway checksums during initial move.
- Define expand/migrate/contract before schema ownership changes.
- Keep source API compatibility while consumers migrate.
- Prove rollback and replay behavior.
- Do not delete source code before destination and consumers are verified.

### Gate 4 — verification and cutover
- Build standalone reactor using the published Numou Framework parent.
- Run unit, architecture, adapter and PostgreSQL integration tests.
- Verify concurrent stock issue and reservation races.
- Verify tenant isolation and idempotency collision behavior.
- Verify outbox replay safety and consumer deduplication.
- Update Supply Chain and Numou catalog only after evidence.

## Known design risks
1. Application services use Instant.now() directly; inject a Clock for deterministic tests.
2. Legacy non-tenant service methods coexist with tenant-scoped facade; define one secure application boundary and migrate callers.
3. SPI default methods throw UnsupportedOperationException; required capabilities should be explicit ports or adapter capability declarations before publishing a stable SPI.
4. Warehouse and StorageLocation models overlap Warehouse ownership and are transitional in this branch.
5. Movement cost/currency needs explicit valuation policy and rounding semantics; do not infer accounting postings.
6. Reservation expiry needs an explicit clock-driven, race-safe transition.
7. Verify transfer is one atomic transaction and both entries share a stable transfer identity.
8. Distinguish on-hand, reserved, allocated, damaged, quarantined and in-transit stock.

## Current migration evidence
- Source subtree: 59 files.
- Destination branch: all 59 source paths are represented; 54 non-POM files have identical Git blob content and five POMs are intentionally adapted to the destination reactor.
- Both original Flyway migrations and all source tests are included.
- Existing destination bootstrap files and contributor guidance are retained.
- The copied implementation still contains legacy physical Warehouse/StorageLocation models and the `inventory_warehouses` table. These are compatibility debt, not an endorsement of Inventory owning WMS topology. A separate contract/schema migration is required before removing them.
- The source subtree has not been deleted. No Maven build, unit tests, PostgreSQL integration tests, or consumer compatibility checks have been run in this environment.

## Next implementation milestone
Resolve the physical-location ownership boundary without breaking the current schema/API: define Warehouse-owned facility/location contracts, retain Inventory-side opaque identifiers, introduce a compatible adapter/schema migration, and add migration/consumer tests. Then run the standalone Maven reactor and PostgreSQL concurrency/tenant/idempotency suite. Do not report extraction complete until those gates pass.
Run the standalone Maven reactor and resolve dependency/build issues, then audit and harden the copied application/SPI/adapter contracts. After tests pass, migrate Supply Chain consumers through a compatibility path. Do not delete the source or claim a production cutover until tenant isolation, concurrency, idempotency, migration replay and rollback are demonstrated.
