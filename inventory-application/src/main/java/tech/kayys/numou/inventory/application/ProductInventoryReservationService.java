package tech.kayys.numou.inventory.application;

import tech.kayys.numou.inventory.application.command.ReserveProductInventoryCommand;
import tech.kayys.numou.inventory.domain.inventory.InventoryCommandKey;
import tech.kayys.numou.inventory.domain.reservation.InventoryReservation;
import tech.kayys.numou.inventory.spi.InventoryProductLinkRepository;
import tech.kayys.numou.inventory.spi.InventoryReservationTenantContext;

import java.time.Clock;
import java.util.Objects;

/**
 * Product-aware reservation facade for commerce and fulfillment integrations.
 * Inventory verifies the canonical product-to-item link and reserves only the
 * explicitly selected item/warehouse. Warehouse selection and product-variant
 * policy remain with the host composition.
 */
public final class ProductInventoryReservationService {
    private static final String COMMAND_SCOPE = "product-stock-reservation";

    private final InventoryProductLinkRepository productLinks;
    private final TenantScopedInventoryService inventory;
    private final InventoryReservationTenantContext tenantContext;
    private final Clock clock;

    public ProductInventoryReservationService(InventoryProductLinkRepository productLinks,
            TenantScopedInventoryService inventory, InventoryReservationTenantContext tenantContext,
            Clock clock) {
        this.productLinks = Objects.requireNonNull(productLinks, "productLinks is required");
        this.inventory = Objects.requireNonNull(inventory, "inventory is required");
        this.tenantContext = Objects.requireNonNull(tenantContext, "tenantContext is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
    }

    public InventoryReservation reserve(ReserveProductInventoryCommand command) {
        Objects.requireNonNull(command, "command is required");
        String tenantId = requiredTenant(tenantContext.requiredTenantId());
        if (!command.expiresAt().isAfter(clock.instant()))
            throw new IllegalArgumentException("reservation expiry must be in the future");

        var link = productLinks.findByInventoryItem(tenantId, command.inventoryItemId())
                .orElseThrow(() -> new IllegalArgumentException("inventory item has no canonical product link"));
        if (!link.productReference().equals(command.productReference()))
            throw new SecurityException("inventory item is not linked to the requested canonical product");

        var item = inventory.findItem(tenantId, command.inventoryItemId());
        if (!item.uom().equals(command.uom()))
            throw new IllegalArgumentException("reservation UOM does not match the canonical inventory item UOM");

        InventoryCommandKey key = new InventoryCommandKey(COMMAND_SCOPE, command.idempotencyKey());
        InventoryReservation reservation = inventory.reserve(tenantId, key,
                command.inventoryItemId(), command.warehouseId(), command.quantity(), command.uom(),
                command.sourceReference(), command.expiresAt());

        if (!tenantId.equals(reservation.tenantId())
                || !command.inventoryItemId().equals(reservation.itemId())
                || !command.warehouseId().equals(reservation.warehouseId())
                || command.quantity().compareTo(reservation.quantity()) != 0
                || !command.uom().equals(reservation.uom())
                || !command.sourceReference().equals(reservation.sourceReference())
                || !command.expiresAt().equals(reservation.expiresAt())) {
            throw new IllegalStateException("Inventory returned a reservation outside the requested intent");
        }
        return reservation;
    }

    private static String requiredTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank())
            throw new SecurityException("Authenticated inventory tenant context is missing");
        String normalized = tenantId.trim();
        if (normalized.length() > 80 || normalized.indexOf(':') >= 0)
            throw new SecurityException("Authenticated inventory tenant context is invalid");
        return normalized;
    }
}
