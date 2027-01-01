package tech.kayys.numou.inventory.spi;

import tech.kayys.numou.inventory.domain.inventory.*;
import tech.kayys.numou.inventory.domain.reservation.*;
import java.math.BigDecimal;
import java.util.List;

/**
 * Persistence boundary for the inventory ledger.
 * Implementations must enforce tenant scope and make conditional stock operations atomic.
 * Multi-instance adapters must use database transactions, row locks, or conditional writes.
 */
public interface InventoryRepository {
    void registerItem(InventoryItem item);
    /** Returns the tenant-bound inventory item master; adapters must scope this lookup to their tenant. */
    default InventoryItem findItem(ItemId itemId) {
        throw new UnsupportedOperationException("This adapter does not implement inventory item lookup");
    }
    /** @deprecated Warehouse master data is managed by numou-warehouse; keep only opaque IDs in Inventory. */
    @Deprecated(forRemoval = false)
    void registerWarehouse(Warehouse warehouse);
    void saveMovement(InventoryMovement movement);
    default InventoryMovement saveMovementIdempotently(InventoryCommandKey key, InventoryMovement movement) {
        throw new UnsupportedOperationException("This adapter does not implement durable command idempotency");
    }
    default InventoryMovement postIssueIfAvailable(InventoryCommandKey key, InventoryMovement movement, BigDecimal requiredQuantity) {
        throw new UnsupportedOperationException("This adapter does not implement durable command idempotency");
    }
    default List<InventoryMovement> postTransferIfAvailable(InventoryCommandKey key, InventoryMovement outbound,
                                                            InventoryMovement inbound, BigDecimal requiredQuantity) {
        throw new UnsupportedOperationException("This adapter does not implement durable command idempotency");
    }
    void postIssueIfAvailable(InventoryMovement movement, BigDecimal requiredQuantity);
    void postTransferIfAvailable(InventoryMovement outbound, InventoryMovement inbound, BigDecimal requiredQuantity);
    default InventoryReservation reserveIfAvailable(InventoryReservation reservation) {
        throw new UnsupportedOperationException("This adapter does not implement reservations");
    }
    /** Idempotent reservation creation; key and reservation payload must be checked atomically. */
    default InventoryReservation reserveIfAvailable(InventoryCommandKey key, InventoryReservation reservation) {
        throw new UnsupportedOperationException("This adapter does not implement idempotent reservations");
    }
    /** Returns the reservation created by this idempotent command, including released/expired outcomes. */
    default java.util.Optional<InventoryReservation> findReservationByCommandKey(InventoryCommandKey key) {
        throw new UnsupportedOperationException("This adapter does not implement reservation command recovery");
    }
    default InventoryReservation findReservation(ReservationId id) {
        throw new UnsupportedOperationException("This adapter does not implement reservations");
    }
    /** Atomically releases a reservation and records a tenant-scoped idempotency receipt. */
    default InventoryReservation releaseReservationIfActive(InventoryCommandKey key, ReservationId reservationId) {
        throw new UnsupportedOperationException("This adapter does not implement idempotent reservation release");
    }
    default InventoryReservation updateReservation(InventoryReservation reservation) {
        throw new UnsupportedOperationException("This adapter does not implement reservations");
    }
    default List<InventoryReservation> findReservations(ItemId itemId, WarehouseId warehouseId) {
        throw new UnsupportedOperationException("This adapter does not implement reservations");
    }
    /** Atomically posts a reserved issue and transitions the reservation; implementations must reject duplicate/conflicting keys. */
    default InventoryMovement postReservedIssue(InventoryCommandKey key, ReservationId reservationId,
                                                InventoryMovement movement, BigDecimal requiredQuantity) {
        throw new UnsupportedOperationException("This adapter does not implement idempotent reserved issues");
    }
    /** Legacy non-idempotent operation retained for compatibility. */
    default InventoryMovement postReservedIssue(ReservationId reservationId, InventoryMovement movement,
                                                BigDecimal requiredQuantity) {
        throw new UnsupportedOperationException("This adapter does not implement reserved issues");
    }
    List<InventoryMovement> findByItemAndWarehouse(ItemId itemId, WarehouseId warehouseId);
    List<InventoryMovement> findByItem(ItemId itemId);
}