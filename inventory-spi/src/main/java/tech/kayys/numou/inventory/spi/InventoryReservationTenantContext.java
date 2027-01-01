package tech.kayys.numou.inventory.spi;

/** Supplies the authenticated tenant for inventory reservation use cases. */
@FunctionalInterface
public interface InventoryReservationTenantContext {
    String requiredTenantId();
}
