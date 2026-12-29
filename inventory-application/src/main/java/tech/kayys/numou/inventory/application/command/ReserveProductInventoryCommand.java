package tech.kayys.numou.inventory.application.command;

import tech.kayys.numou.inventory.domain.catalog.ProductReference;
import tech.kayys.numou.inventory.domain.inventory.ItemId;
import tech.kayys.numou.inventory.domain.inventory.WarehouseId;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.time.temporal.ChronoUnit;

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
        quantity = quantity.stripTrailingZeros();
        if (quantity.scale() > 8) throw new IllegalArgumentException("quantity supports at most 8 decimal places");
        if (quantity.precision() - quantity.scale() > 16)
            throw new IllegalArgumentException("quantity exceeds the inventory NUMERIC(24,8) range");
        uom = required(uom, "uom");
        if (uom.length() > 80) throw new IllegalArgumentException("uom exceeds 80 characters");
        sourceReference = required(sourceReference, "sourceReference");
        if (sourceReference.length() > 500) throw new IllegalArgumentException("sourceReference exceeds 500 characters");
        Objects.requireNonNull(expiresAt, "expiresAt is required");
        expiresAt = expiresAt.truncatedTo(ChronoUnit.MICROS);
        idempotencyKey = required(idempotencyKey, "idempotencyKey");
        if (idempotencyKey.length() > 200) throw new IllegalArgumentException("idempotencyKey exceeds 200 characters");
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value.trim();
    }
}
