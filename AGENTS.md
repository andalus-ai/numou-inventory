# Numou Inventory — Contributor and Agent Guidelines

These rules complement Numou Core contributor guidelines. Source code and tests are authoritative for implementation status; architecture documents are targets, not evidence of completion.

## Before changing code
1. Identify the inventory invariant and owning aggregate/use case.
2. Inspect implementation, consumers, tests, migrations, Maven parent and published contracts before moving or replacing anything.
3. Preserve artifact coordinates and public behavior unless a reviewed migration explicitly changes them.
4. Prefer coherent, tested milestones. Do not create parallel implementations to make extraction appear complete.

## Ownership
- Inventory owns stock identity within an inventory context, immutable stock movements, balances/projections, reservations, adjustments, stock-count records, lot/batch/serial stock identity and inventory policies.
- Product owns canonical product identity and catalog master data. Inventory stores stable product references and inventory-specific attributes only.
- Warehouse owns warehouse/facility topology, bins/locations and physical execution. Inventory references warehouse/location IDs but does not own a competing WMS model.
- Procurement owns requisitions, sourcing, supplier quotations, purchase orders and commitments. Inventory consumes accepted-receipt facts; a purchase order alone never increases stock.
- Fulfillment owns demand allocation orchestration and fulfillment lifecycle. Inventory owns authoritative reservation and stock movement records.
- Logistics owns transportation, carrier and delivery execution.
- Finance/Accounting owns financial ledgers and postings. Inventory valuation facts/contracts must not become a competing general ledger or payables lifecycle.
- Numou Core/Foundation owns neutral Money, Quantity, Unit, tenancy and shared primitives. Do not duplicate them.

## Architecture
- Domain is independent of Quarkus, persistence, transport and infrastructure.
- Application use cases depend on domain and outbound ports; adapters implement ports.
- Keep SPI/contracts explicit and stable. Avoid dependencies on another capability's private implementation or database.
- Tenant identity and authorization are explicit at application boundaries and enforced again in persistence queries/constraints. Every repository instance, including the in-memory reference adapter, is scoped to exactly one tenant; never share an instance across tenants.
- Stock posting, reservation, release, issue and transfer are transactionally safe under concurrency.
- Idempotency keys are tenant-scoped, payload-bound and durably recorded in the same transaction as the business effect.
- Use transactional outbox for externally observable committed events. Never publish before commit.
- Preserve immutable movement history; corrections use compensating movements.
- Do not claim atomicity where the adapter cannot provide a shared transaction/unit of work.
- Keep deployment topology neutral: standalone service, modular monolith and distributed deployment use the same domain/application behavior.

## Migration rules
- Extraction is staged. Do not delete the source inventory tree from numou-supply-chain until destination build, tests, migration compatibility, consumer migration and rollback plan are verified.
- Maintain a migration inventory mapping every source file/package, artifact, public type, database object and consumer to its destination or explicit disposition.
- Warehouse and StorageLocation ownership must be reviewed and transferred to numou-warehouse; Inventory retains stable external identifiers. Do not break consumers without compatibility adapters.
- Preserve database schema and Flyway history initially. Schema ownership changes require an expand/migrate/contract plan.
- Update Numou catalog only with evidence-backed status; repository existence is not implementation completeness.

## Verification
Run reactor tests and PostgreSQL integration tests, including concurrency, idempotency and tenant-isolation cases. Record exact commands/results. Do not mark a milestone complete if tests were not run.