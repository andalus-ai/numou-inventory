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

## Extraction status
This repository is being established as the destination for the existing inventory implementation in numou-supply-chain. This bootstrap does not mean source migration is complete. The source tree remains authoritative until code, tests, migrations, consumers and CI checks have been migrated and verified. See docs/EXTRACTION-PLAN.md.

Read AGENTS.md before making changes. The Maven parent is the shared Numou Framework published by Numou Core.