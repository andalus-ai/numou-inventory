package tech.kayys.numou.inventory.adapter.postgres;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import tech.kayys.numou.inventory.domain.inventory.*;
import tech.kayys.numou.inventory.domain.reservation.*;
import tech.kayys.numou.inventory.domain.location.StorageLocationId;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class PostgresInventoryRepositoryTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private DataSource dataSource;
    private PostgresInventoryRepository repository;
    private ItemId item;
    private WarehouseId warehouse;

    @BeforeEach
    void setUp() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(POSTGRES.getJdbcUrl());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
        dataSource = ds;
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        repository = new PostgresInventoryRepository(ds, "tenant-test");
        item = ItemId.generate();
        warehouse = WarehouseId.generate();
        repository.saveMovement(movement(MovementType.RECEIPT, new BigDecimal("10"), "opening"));
    }

    @Test
    void tenant_scopes_cannot_read_each_others_movements_or_create_foreign_reservations() {
        PostgresInventoryRepository otherTenant = new PostgresInventoryRepository(dataSource, "tenant-other");
        assertTrue(otherTenant.findByItem(item).isEmpty());
        InventoryReservation foreign = reservation(new BigDecimal("1"), "foreign-line");
        assertThrows(SecurityException.class, () -> otherTenant.reserveIfAvailable(foreign));
    }

    @Test
    void reservation_command_replay_returns_original_and_conflicting_payload_is_rejected() {
        InventoryCommandKey key = new InventoryCommandKey("checkout", "line-1");
        InventoryReservation request = reservation(new BigDecimal("3"), "order-line-1");
        InventoryReservation created = repository.reserveIfAvailable(key, request);
        InventoryReservation replayRequest = new InventoryReservation(ReservationId.generate(), request.tenantId(),
                request.itemId(), request.warehouseId(), request.storageLocationId(), request.quantity(), request.uom(),
                request.status(), request.sourceReference(), request.createdAt(), request.expiresAt(), request.version());
        InventoryReservation replay = repository.reserveIfAvailable(key, replayRequest);

        assertEquals(created.id(), replay.id());
        assertEquals(created.id(), repository.findReservationByCommandKey(key).orElseThrow().id());
        assertThrows(IllegalArgumentException.class, () -> repository.reserveIfAvailable(key,
                reservation(new BigDecimal("4"), "order-line-1")));
    }

    @Test
    void release_command_replay_is_atomic_and_payload_bound() {
        InventoryReservation first = repository.reserveIfAvailable(reservation(BigDecimal.ONE, "release-line-1"));
        InventoryReservation second = repository.reserveIfAvailable(reservation(BigDecimal.ONE, "release-line-2"));
        InventoryCommandKey key = new InventoryCommandKey("fulfillment:release", "release-command-1");

        InventoryReservation released = repository.releaseReservationIfActive(key, first.id());
        InventoryReservation replay = repository.releaseReservationIfActive(key, first.id());

        assertEquals(ReservationStatus.RELEASED, released.status());
        assertEquals(released.id(), replay.id());
        assertEquals(released.version(), replay.version());
        assertThrows(IllegalArgumentException.class,
                () -> repository.releaseReservationIfActive(key, second.id()));
    }

    @Test
    void concurrent_reservations_cannot_oversell_stock() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<Boolean> reserve = () -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) throw new TimeoutException("start gate timed out");
                try {
                    repository.reserveIfAvailable(
                            new InventoryCommandKey("checkout", "concurrent-" + Thread.currentThread().getId()),
                            reservation(new BigDecimal("6"), "concurrent-line"));
                    return true;
                } catch (IllegalStateException insufficientStock) {
                    return false;
                }
            };
            Future<Boolean> first = pool.submit(reserve);
            Future<Boolean> second = pool.submit(reserve);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS),
                    "exactly one 6-unit reservation should succeed against 10 units");
            assertEquals(new BigDecimal("6.00000000"), repository.findReservations(item, warehouse).stream()
                    .filter(r -> r.status() == ReservationStatus.ACTIVE)
                    .map(InventoryReservation::quantity).reduce(BigDecimal.ZERO, BigDecimal::add));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrent_same_key_for_different_stock_locations_returns_one_operation_and_a_payload_conflict() throws Exception {
        ItemId otherItem = ItemId.generate();
        WarehouseId otherWarehouse = WarehouseId.generate();
        repository.saveMovement(new InventoryMovement(MovementId.generate(), otherItem, otherWarehouse,
                MovementType.RECEIPT, new BigDecimal("10"), new BigDecimal("2.00"), "IDR",
                "opening-other", Instant.now()));

        InventoryCommandKey sharedKey = new InventoryCommandKey("checkout", "same-command");
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> first = () -> reserveWithSharedKey(sharedKey, item, warehouse, "line-primary", ready, start);
            Callable<Boolean> second = () -> reserveWithSharedKey(sharedKey, otherItem, otherWarehouse, "line-other", ready, start);
            Future<Boolean> a = pool.submit(first);
            Future<Boolean> b = pool.submit(second);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            // Exactly one request wins; the other observes the persisted fingerprint
            // and receives a semantic idempotency conflict rather than a unique-key
            // database error or a second reservation.
            assertNotEquals(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            long primaryReservations = repository.findReservations(item, warehouse).size();
            long otherReservations = repository.findReservations(otherItem, otherWarehouse).size();
            assertEquals(1, primaryReservations + otherReservations);
        } finally {
            pool.shutdownNow();
        }
    }


    @Test
    void reservation_transition_rejects_changes_to_storage_location_or_expiry() {
        Instant createdAt = Instant.now();
        Instant expiresAt = createdAt.plusSeconds(300);
        StorageLocationId location = StorageLocationId.generate();
        InventoryReservation original = new InventoryReservation(ReservationId.generate(), "tenant-test",
                item, warehouse, location, new BigDecimal("2"), "EA", ReservationStatus.ACTIVE,
                "identity-check", createdAt, expiresAt, 1);
        repository.reserveIfAvailable(original);

        InventoryReservation changedLocation = new InventoryReservation(original.id(), original.tenantId(),
                item, warehouse, StorageLocationId.generate(), original.quantity(), original.uom(),
                ReservationStatus.RELEASED, original.sourceReference(), createdAt, expiresAt, 2);
        InventoryReservation changedExpiry = new InventoryReservation(original.id(), original.tenantId(),
                item, warehouse, location, original.quantity(), original.uom(), ReservationStatus.RELEASED,
                original.sourceReference(), createdAt, expiresAt.plusSeconds(60), 2);

        assertThrows(IllegalArgumentException.class, () -> repository.updateReservation(changedLocation));
        assertThrows(IllegalArgumentException.class, () -> repository.updateReservation(changedExpiry));
        assertEquals(ReservationStatus.ACTIVE, repository.findReservation(original.id()).status());
    void reservation_expiring_exactly_now_cannot_be_committed() {
        Instant now = Instant.parse("2026-12-31T00:00:00Z");
        PostgresInventoryRepository fixedClockRepository =
                new PostgresInventoryRepository(dataSource, "tenant-test",
                        java.time.Clock.fixed(now, java.time.ZoneOffset.UTC));
        InventoryReservation expired = new InventoryReservation(ReservationId.generate(), "tenant-test",
                item, warehouse, null, new BigDecimal("2"), "EA", ReservationStatus.ACTIVE,
                "expiry-boundary", now.minusSeconds(60), now, 1);
        fixedClockRepository.reserveIfAvailable(expired);

        assertThrows(IllegalStateException.class, () -> fixedClockRepository.postReservedIssue(
                expired.id(), movement(MovementType.ISSUE, new BigDecimal("-2"), "expired-issue"),
                new BigDecimal("2")));
        assertEquals(ReservationStatus.ACTIVE, fixedClockRepository.findReservation(expired.id()).status());
        fixedClockRepository.postIssueIfAvailable(
                movement(MovementType.ISSUE, new BigDecimal("-4"), "available-after-expiry"),
                new BigDecimal("4"));
        assertEquals(2, fixedClockRepository.findByItem(item).size());
    }

    @Test
    void idempotent_reserved_issue_replays_after_reservation_is_committed() {
        Instant now = Instant.parse("2026-12-31T00:00:00Z");
        PostgresInventoryRepository fixedClockRepository =
                new PostgresInventoryRepository(dataSource, "tenant-test",
                        java.time.Clock.fixed(now, java.time.ZoneOffset.UTC));
        InventoryReservation active = new InventoryReservation(ReservationId.generate(), "tenant-test",
                item, warehouse, null, new BigDecimal("2"), "EA", ReservationStatus.ACTIVE,
                "idempotent-issue", now.minusSeconds(60), now.plusSeconds(300), 1);
        fixedClockRepository.reserveIfAvailable(active);
        InventoryCommandKey key = new InventoryCommandKey("fulfillment", "issue-1");
        InventoryMovement first = movement(MovementType.ISSUE, new BigDecimal("-2"), "fulfill-1");
        InventoryMovement retry = movement(MovementType.ISSUE, new BigDecimal("-2"), "fulfill-1");

        InventoryMovement posted = fixedClockRepository.postReservedIssue(key, active.id(), first, new BigDecimal("2"));
        InventoryMovement replayed = fixedClockRepository.postReservedIssue(key, active.id(), retry, new BigDecimal("2"));

        assertEquals(posted.id(), replayed.id());
        assertEquals(ReservationStatus.COMMITTED, fixedClockRepository.findReservation(active.id()).status());
        assertEquals(2, fixedClockRepository.findByItem(item).size());
    }

    private boolean reserveWithSharedKey(InventoryCommandKey key, ItemId requestedItem,
                                         WarehouseId requestedWarehouse, String source,
                                         CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) throw new TimeoutException("start gate timed out");
        InventoryReservation requested = new InventoryReservation(ReservationId.generate(), "tenant-test",
                requestedItem, requestedWarehouse, null, new BigDecimal("2"), "EA", ReservationStatus.ACTIVE,
                source, Instant.now(), Instant.now().plusSeconds(300), 1);
        try {
            repository.reserveIfAvailable(key, requested);
            return true;
        } catch (IllegalArgumentException expectedFingerprintConflict) {
            return false;
        }
    }

    private InventoryReservation reservation(BigDecimal quantity, String source) {
        return new InventoryReservation(ReservationId.generate(), "tenant-test", item, warehouse, null,
                quantity, "EA", ReservationStatus.ACTIVE, source, Instant.now(),
                Instant.now().plusSeconds(300), 1);
    }

    private InventoryMovement movement(MovementType type, BigDecimal quantity, String reference) {
        return new InventoryMovement(MovementId.generate(), item, warehouse, type, quantity,
                new BigDecimal("2.00"), "IDR", reference, Instant.now());
    }
}
