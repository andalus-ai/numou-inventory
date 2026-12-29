package tech.kayys.numou.inventory.application.command;

import tech.kayys.numou.inventory.domain.catalog.ProductReference;
import tech.kayys.numou.inventory.domain.inventory.ItemId;
import tech.kayys.numou.inventory.domain.inventory.WarehouseId;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Normalized stock reservation request from an external commerce/fulfillment host.
 * The inventory item and warehouse are explicit: Inventory does not guess a SKU
 * variant or choose a physical fulfillment location.
 */
public record ReserveProductInventoryCommand(
        ProductReference productReference,
        ItemId inventoryItemId,
        WarehouseId warehouseId,
        BigDecimal quantity,
        String uom,
        String sourceReference,
        Instant expiresAt,
        String idempotencyKey
) {
    public ReserveProductInventoryCommand {
        Objects.requireNonNull(productReference, "productReference is required");
        Objects.requireNonNull(inventoryItemId, "inventoryItemId is required");
        Objects.requireNonNull(warehouseId, "warehouseId is required");
        Objects.requireNonNull(quantity, "quantity is required");
        if (quantity.signum() <= 0) throw new IllegalArgumentException("quantity must be positive");
        uom = required(uom, "uom");
        sourceReference = required(sourceReference, "sourceReference");
        Objects.requireNonNull(expiresAt, "expiresAt is required");
        idempotencyKey = required(idempotencyKey, "idempotencyKey");
        if (idempotencyKey.length() > 200) throw new IllegalArgumentException("idempotencyKey exceeds 200 characters");
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value.trim();
    }
}
