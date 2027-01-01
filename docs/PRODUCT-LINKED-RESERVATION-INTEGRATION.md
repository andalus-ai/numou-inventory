# Product-linked reservation integration

## Boundary

Inventory exposes a reusable application facade for commerce and fulfillment hosts without depending on Marketplace or Commerce packages.

- Product owns canonical product identity.
- Inventory owns inventory item identity, stock ledger, availability, reservations, and reservation idempotency.
- Warehouse owns facility topology and warehouse execution. The host/Warehouse composition chooses the fulfillment warehouse; Inventory does not guess one.
- Commerce/Marketplace owns listings, offerings, seller and cart identity.

## Reservation flow

`ProductInventoryReservationService` accepts a normalized request containing canonical product reference, explicit inventory item ID, explicit warehouse ID, quantity, UOM, source reference, expiry, and stable idempotency key.

1. Resolve the authenticated tenant from `InventoryReservationTenantContext`; no tenant ID is accepted from the command payload.
2. Verify `InventoryProductLinkRepository.findByInventoryItem(tenant,item)` links the explicit item to the requested canonical product.
3. Load the tenant-scoped Inventory item master and require the request UOM to equal the item's canonical UOM.
4. Require a future expiry and normalized quantity precision compatible with the Inventory PostgreSQL schema.
5. Reserve through `TenantScopedInventoryService` using the stable `product-stock-reservation` command scope. The tenant facade adds tenant scope to the key.
6. Return the authoritative Inventory reservation, including its lifecycle status and expiry.

The service verifies that the returned reservation matches the requested tenant, item, warehouse, quantity, UOM, source reference, and expiry. A replay returns the original reservation; a changed request under the same key is rejected by the durable Inventory adapter.

## Explicit mapping rules

A product may link to multiple inventory items (variants, packs, or separately stocked units). The host must resolve the correct inventory item and pass its ID explicitly. Inventory will reject an item that is not linked to the supplied canonical product reference.

The warehouse ID is also explicit. It must come from a tenant-authorized Warehouse/location policy or host composition. Do not select an arbitrary warehouse or infer one from the product link.

The UOM must come from the Inventory item master. The application facade verifies it before reservation. Quantity is normalized to at most eight decimal places, matching the current PostgreSQL inventory quantity precision; expiry is normalized to PostgreSQL microsecond precision so retries are stable.

## Recovery and lifecycle

The idempotency key must be stable across the checkout attempt's retries. After an uncertain timeout, recover the reservation using the exact same tenant-scoped command key; do not issue a new reservation key. A successful reservation is not a seller order, payment, or fulfillment completion.

Release, expiry, and reserved stock issue remain Inventory-owned operations. The checkout coordinator must not manipulate stock balances or create its own reservation table.

## Limitations

This facade validates product-to-item identity and UOM, and accepts an explicit warehouse. It does not implement the Warehouse-owned seller/channel/location selection policy, variant matching, or a distributed Marketplace adapter. Those remain host composition responsibilities.
