package tech.kayys.numou.inventory.adapter.memory;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.inventory.domain.inventory.*;
import tech.kayys.numou.inventory.domain.reservation.*;
import tech.kayys.numou.inventory.domain.location.StorageLocationId;
import java.math.BigDecimal;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

class InventoryReservationAvailabilityTest {
    @Test
    void reservations_reduce_available_stock_and_prevent_unreserved_issue() {
        var repo = new InMemoryInventoryRepository();
        var item = ItemId.generate(); var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "10", "OPENING"));
        var reservation = InventoryReservation.create("tenant-a", item, warehouse,
                new BigDecimal("7"), "EA", "ORDER-1", null);
        repo.reserveIfAvailable(reservation);

        assertEquals(new BigDecimal("10"), balance(repo, item, warehouse).onHand());
        assertEquals(new BigDecimal("7"), balance(repo, item, warehouse).reserved());
        assertEquals(new BigDecimal("3"), balance(repo, item, warehouse).available());
        assertThrows(IllegalStateException.class, () -> repo.postIssueIfAvailable(
                movement(item, warehouse, MovementType.ISSUE, "-4", "UNRESERVED"), new BigDecimal("4")));
    }

    @Test
    void reserved_issue_posts_movement_and_commits_reservation_atomically() {
        var repo = new InMemoryInventoryRepository();
        var item = ItemId.generate(); var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "10", "OPENING"));
        var reservation = repo.reserveIfAvailable(InventoryReservation.create("tenant-a", item, warehouse,
                new BigDecimal("4"), "EA", "ORDER-2", null));
        var issue = movement(item, warehouse, MovementType.ISSUE, "-4", "FULFILL-2");

        repo.postReservedIssue(reservation.id(), issue, new BigDecimal("4"));

        assertEquals(ReservationStatus.COMMITTED, repo.findReservation(reservation.id()).status());
        assertEquals(new BigDecimal("6"), balance(repo, item, warehouse).onHand());
        assertEquals(BigDecimal.ZERO, balance(repo, item, warehouse).reserved());
    }

    @Test
    void reservation_cannot_overbook_available_stock() {
        var repo = new InMemoryInventoryRepository();
        var item = ItemId.generate(); var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "5", "OPENING"));
        repo.reserveIfAvailable(InventoryReservation.create("tenant-a", item, warehouse,
                new BigDecimal("4"), "EA", "ORDER-3", null));
        assertThrows(SecurityException.class, () -> repo.reserveIfAvailable(
                InventoryReservation.create("tenant-b", item, warehouse, new BigDecimal("2"), "EA", "ORDER-4", null)));
    }

    @Test
    void explicit_repository_tenant_rejects_cross_tenant_reservation_and_command_replay() {
        var repo = new InMemoryInventoryRepository("tenant-a");
        var item = ItemId.generate();
        var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "10", "OPENING"));
        var key = new InventoryCommandKey("fulfillment.reserve", "same-key");
        var tenantA = InventoryReservation.create("tenant-a", item, warehouse,
                new BigDecimal("2"), "EA", "ORDER-A", null);
        repo.reserveIfAvailable(key, tenantA);

        var tenantB = InventoryReservation.create("tenant-b", item, warehouse,
                new BigDecimal("2"), "EA", "ORDER-B", null);
        assertThrows(SecurityException.class, () -> repo.reserveIfAvailable(key, tenantB));
        assertThrows(SecurityException.class, () -> repo.reserveIfAvailable(tenantB));
        assertEquals("tenant-a", repo.findReservationByCommandKey(key).orElseThrow().tenantId());
        assertEquals(1, repo.findReservations(item, warehouse).size());
    }

    @Test
    void legacy_repository_binds_to_first_reservation_tenant() {
        var repo = new InMemoryInventoryRepository();
        var item = ItemId.generate();
        var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "10", "OPENING"));
        repo.reserveIfAvailable(InventoryReservation.create("tenant-a", item, warehouse,
                new BigDecimal("1"), "EA", "ORDER-A", null));

        assertThrows(SecurityException.class, () -> repo.reserveIfAvailable(InventoryReservation.create(
                "tenant-b", item, warehouse, new BigDecimal("1"), "EA", "ORDER-B", null)));
    }

    @Test
    void releasing_reservation_restores_availability_and_stale_transition_is_rejected() {
        var repo = new InMemoryInventoryRepository();
        var item = ItemId.generate(); var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "5", "OPENING"));
        var reservation = repo.reserveIfAvailable(InventoryReservation.create("tenant-a", item, warehouse,
                new BigDecimal("4"), "EA", "ORDER-RELEASE", null));
        var released = repo.updateReservation(reservation.release());
        assertEquals(ReservationStatus.RELEASED, released.status());
        assertEquals(new BigDecimal("5"), balance(repo, item, warehouse).available());
        assertThrows(IllegalStateException.class, () -> repo.updateReservation(reservation.release()));
    }

    @Test
    void concurrent_reservations_cannot_overbook_stock() throws Exception {
        var repo = new InMemoryInventoryRepository();
        var item = ItemId.generate(); var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "5", "OPENING"));
        var start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> a = executor.submit(() -> tryReserve(repo, item, warehouse, "ORDER-A", start));
            Future<Boolean> b = executor.submit(() -> tryReserve(repo, item, warehouse, "ORDER-B", start));
            start.countDown();
            assertEquals(1, (a.get() ? 1 : 0) + (b.get() ? 1 : 0));
            assertEquals(new BigDecimal("4"), balance(repo, item, warehouse).reserved());
        } finally {
            executor.shutdownNow();
        }
    }


    @Test
    void committed_reservation_cannot_be_consumed_twice() {
        var repo = new InMemoryInventoryRepository();
        var item = ItemId.generate();
        var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "5", "OPENING"));
        var reservation = repo.reserveIfAvailable(InventoryReservation.create("tenant-a", item, warehouse,
                new BigDecimal("2"), "EA", "ORDER-ONCE", null));
        repo.postReservedIssue(reservation.id(), movement(item, warehouse, MovementType.ISSUE, "-2", "FULFILL-ONCE"),
                new BigDecimal("2"));

        assertThrows(IllegalStateException.class, () -> repo.postReservedIssue(reservation.id(),
                movement(item, warehouse, MovementType.ISSUE, "-2", "FULFILL-ONCE"), new BigDecimal("2")));
        assertEquals(new BigDecimal("3"), balance(repo, item, warehouse).onHand());
        assertEquals(2, repo.findByItem(item).size());
    }


    @Test
    void reservation_transition_rejects_changes_to_storage_location_or_expiry() {
        var repo = new InMemoryInventoryRepository();
        var item = ItemId.generate();
        var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "5", "OPENING"));
        var location = StorageLocationId.generate();
        var expiresAt = Instant.now().plusSeconds(300);
        var reservation = new InventoryReservation(ReservationId.generate(), "tenant-a", item, warehouse,
                location, new BigDecimal("2"), "EA", ReservationStatus.ACTIVE, "ORDER-IDENTITY",
                Instant.now(), expiresAt, 1);
        repo.reserveIfAvailable(reservation);

        var changedLocation = new InventoryReservation(reservation.id(), reservation.tenantId(), item, warehouse,
                StorageLocationId.generate(), reservation.quantity(), reservation.uom(), ReservationStatus.RELEASED,
                reservation.sourceReference(), reservation.createdAt(), expiresAt, 2);
        var changedExpiry = new InventoryReservation(reservation.id(), reservation.tenantId(), item, warehouse,
                location, reservation.quantity(), reservation.uom(), ReservationStatus.RELEASED,
                reservation.sourceReference(), reservation.createdAt(), expiresAt.plusSeconds(60), 2);

        assertThrows(IllegalArgumentException.class, () -> repo.updateReservation(changedLocation));
        assertThrows(IllegalArgumentException.class, () -> repo.updateReservation(changedExpiry));
        assertEquals(ReservationStatus.ACTIVE, repo.findReservation(reservation.id()).status());
    void reservation_expiring_exactly_now_cannot_be_committed() {
        Instant now = Instant.parse("2026-12-31T00:00:00Z");
        var repo = new InMemoryInventoryRepository(java.time.Clock.fixed(now, java.time.ZoneOffset.UTC));
        var item = ItemId.generate();
        var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "5", "OPENING"));
        var reservation = new InventoryReservation(ReservationId.generate(), "tenant-a", item, warehouse,
                null, new BigDecimal("2"), "EA", ReservationStatus.ACTIVE, "EXPIRY-BOUNDARY",
                now.minusSeconds(60), now, 1);
        repo.reserveIfAvailable(reservation);

        assertThrows(IllegalStateException.class, () -> repo.postReservedIssue(
                reservation.id(), movement(item, warehouse, MovementType.ISSUE, "-2", "EXPIRED-ISSUE"),
                new BigDecimal("2")));
        assertEquals(ReservationStatus.ACTIVE, repo.findReservation(reservation.id()).status());
        repo.postIssueIfAvailable(movement(item, warehouse, MovementType.ISSUE, "-4", "AVAILABLE-AFTER-EXPIRY"),
                new BigDecimal("4"));
        assertEquals(2, repo.findByItem(item).size());
    }

    @Test
    void idempotent_reserved_issue_replays_after_reservation_is_committed() {
        Instant now = Instant.parse("2026-12-31T00:00:00Z");
        var repo = new InMemoryInventoryRepository(java.time.Clock.fixed(now, java.time.ZoneOffset.UTC));
        var item = ItemId.generate();
        var warehouse = WarehouseId.generate();
        repo.saveMovement(movement(item, warehouse, MovementType.RECEIPT, "5", "OPENING"));
        var reservation = new InventoryReservation(ReservationId.generate(), "tenant-a", item, warehouse,
                null, new BigDecimal("2"), "EA", ReservationStatus.ACTIVE, "IDEMPOTENT-ISSUE",
                now.minusSeconds(60), now.plusSeconds(300), 1);
        repo.reserveIfAvailable(reservation);
        var key = new InventoryCommandKey("fulfillment", "issue-1");
        var first = movement(item, warehouse, MovementType.ISSUE, "-2", "FULFILL-1");
        var replayAttempt = movement(item, warehouse, MovementType.ISSUE, "-2", "FULFILL-1");

        var posted = repo.postReservedIssue(key, reservation.id(), first, new BigDecimal("2"));
        var replayed = repo.postReservedIssue(key, reservation.id(), replayAttempt, new BigDecimal("2"));

        assertEquals(posted.id(), replayed.id());
        assertEquals(ReservationStatus.COMMITTED, repo.findReservation(reservation.id()).status());
        assertEquals(2, repo.findByItem(item).size());
        assertEquals(new BigDecimal("3"), balance(repo, item, warehouse).onHand());
    }

    private static boolean tryReserve(InMemoryInventoryRepository repo, ItemId item, WarehouseId warehouse,
                                      String reference, CountDownLatch start) throws InterruptedException {
        start.await();
        try {
            repo.reserveIfAvailable(InventoryReservation.create("tenant-a", item, warehouse,
                    new BigDecimal("4"), "EA", reference, null));
            return true;
        } catch (IllegalStateException insufficient) {
            return false;
        }
    }

    private static StockBalance balance(InMemoryInventoryRepository repo, ItemId item, WarehouseId warehouse) {
        var movements = repo.findByItemAndWarehouse(item, warehouse);
        BigDecimal onHand = movements.stream().map(InventoryMovement::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal reserved = repo.findReservations(item, warehouse).stream()
                .filter(r -> r.status() == ReservationStatus.ACTIVE)
                .filter(r -> r.expiresAt() == null || r.expiresAt().isAfter(Instant.now()))
                .map(InventoryReservation::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new StockBalance(item, warehouse, onHand, reserved, onHand.subtract(reserved).max(BigDecimal.ZERO), BigDecimal.ZERO);
    }

    private static InventoryMovement movement(ItemId item, WarehouseId warehouse, MovementType type, String quantity, String ref) {
        return new InventoryMovement(MovementId.generate(), item, warehouse, type, new BigDecimal(quantity),
                new BigDecimal("1"), "USD", ref, Instant.now());
    }
}
