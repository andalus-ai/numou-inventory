# Numou Inventory

Numou Inventory is the reusable inventory bounded context for stock identity, immutable stock movements, stock balances, reservations and inventory policies.

It is designed for retail, wholesale, manufacturing, construction, F&B, agriculture, healthcare and other domains without requiring adoption of the wider Supply Chain platform.

## Ownership boundaries
- Product: canonical product/catalog identity.
- Inventory: stock ledger, balances, reservations, adjustments and inventory-specific tracking.
- Warehouse: physical facilities, storage topology and warehouse execution.
- Procurement: sourcing, supplier commitments and purchase orders.
- Fulfillment: demand allocation orchestration and fulfillment lifecycle.
- Logistics: transportation and delivery.
- Finance: accounting ledger, payables and financial reporting.
- Numou Core/Foundation: shared Money, Quantity, Unit and tenancy primitives.

A purchase order is not a stock receipt. Inventory changes only from an accepted, authorized inventory transaction. Warehouse executes physical work; Inventory records authoritative stock effects.

## Repository layout
| Module | Responsibility |
|---|---|
| inventory-domain | Aggregates, value objects, policies and domain events |
| inventory-spi | Outbound persistence and integration ports |
| inventory-application | Use cases, transaction orchestration and application contracts |
| inventory-adapter | Persistence, messaging and runtime adapters |

## Tenant isolation\n\nThe PostgreSQL adapter is tenant-bound at construction. The in-memory reference adapter is also single-tenant per instance: construct it with the tenant ID (`new InMemoryInventoryRepository(tenantId)`) and scope the instance to that tenant. Legacy constructors bind on the first reservation operation for compatibility. Never register one in-memory repository as a cross-tenant singleton; movement and item contracts do not carry tenant IDs, so the instance boundary is essential.\n\n## Extraction status
The source implementation, tests, and Flyway V1/V2 migrations have been copied to the extraction branch. The five Maven POMs are adapted for the standalone destination reactor. This is an implementation migration milestone, not a completed cutover: Warehouse/StorageLocation compatibility models remain transitional, the source tree remains authoritative, and no Maven or PostgreSQL tests have yet been run. See docs/EXTRACTION-PLAN.md and docs/ARCHITECTURE.md.

Product-linked checkout reservation integration is documented in [docs/PRODUCT-LINKED-RESERVATION-INTEGRATION.md](docs/PRODUCT-LINKED-RESERVATION-INTEGRATION.md). It validates canonical product-to-item links and UOM while requiring an explicit warehouse selection from the host/Warehouse composition.

Read AGENTS.md before making changes. The Maven parent is the shared Numou Framework published by Numou Core.