package tech.kayys.numou.inventory.adapter.postgres;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.inventory.spi.InventoryOutbox;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class PostgresInventoryOutboxTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private DataSource dataSource;
    private PostgresInventoryOutbox outbox;

    @BeforeEach
    void setUp() throws Exception {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(POSTGRES.getJdbcUrl());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
        dataSource = ds;
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        try (Connection connection = ds.getConnection();
             PreparedStatement statement = connection.prepareStatement("DELETE FROM inventory_outbox_events")) {
            statement.executeUpdate();
        }
        outbox = new PostgresInventoryOutbox(ds);
    }

    @Test
    void leases_only_due_events_for_the_requested_tenant_and_increments_attempts() throws Exception {
        UUID tenantEvent = insert("tenant-a", Instant.now().minusSeconds(10), Instant.now().minusSeconds(10));
        insert("tenant-b", Instant.now().minusSeconds(10), Instant.now().minusSeconds(10));

        Instant now = Instant.now();
        List<InventoryOutbox.Delivery> deliveries =
                outbox.lease("tenant-a", "worker-a", now, now.plusSeconds(30), 10);

        assertEquals(1, deliveries.size());
        assertEquals(tenantEvent, deliveries.getFirst().event().eventId());
        assertEquals(1, deliveries.getFirst().attemptCount());
        assertTrue(outbox.lease("tenant-a", "worker-b", now, now.plusSeconds(30), 10).isEmpty());
    }

    @Test
    void concurrent_workers_claim_disjoint_events() throws Exception {
        UUID firstEvent = insert("tenant-a", Instant.now().minusSeconds(10), Instant.now().minusSeconds(10));
        UUID secondEvent = insert("tenant-a", Instant.now().minusSeconds(10), Instant.now().minusSeconds(10));
        Instant now = Instant.now();
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<List<InventoryOutbox.Delivery>> first = workers.submit(
                    () -> outbox.lease("tenant-a", "worker-a", now, now.plusSeconds(30), 1));
            Future<List<InventoryOutbox.Delivery>> second = workers.submit(
                    () -> outbox.lease("tenant-a", "worker-b", now, now.plusSeconds(30), 1));

            List<InventoryOutbox.Delivery> firstBatch = first.get();
            List<InventoryOutbox.Delivery> secondBatch = second.get();
            assertEquals(1, firstBatch.size());
            assertEquals(1, secondBatch.size());
            assertNotEquals(firstBatch.get(0).event().eventId(), secondBatch.get(0).event().eventId());
            assertTrue(List.of(firstEvent, secondEvent).contains(firstBatch.get(0).event().eventId()));
            assertTrue(List.of(firstEvent, secondEvent).contains(secondBatch.get(0).event().eventId()));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void expired_lease_can_be_reclaimed_and_old_worker_cannot_acknowledge() throws Exception {
        UUID eventId = insert("tenant-a", Instant.now().minusSeconds(20), Instant.now().minusSeconds(20));
        Instant firstLeaseAt = Instant.now();
        outbox.lease("tenant-a", "worker-old", firstLeaseAt, firstLeaseAt.plusSeconds(1), 1);

        Instant reclaimedAt = firstLeaseAt.plusSeconds(2);
        List<InventoryOutbox.Delivery> reclaimed =
                outbox.lease("tenant-a", "worker-new", reclaimedAt, reclaimedAt.plusSeconds(30), 1);

        assertEquals(1, reclaimed.size());
        assertEquals(eventId, reclaimed.getFirst().event().eventId());
        assertEquals(2, reclaimed.getFirst().attemptCount());
        assertThrows(IllegalStateException.class,
                () -> outbox.acknowledge("tenant-a", eventId, "worker-old", Instant.now()));
        outbox.acknowledge("tenant-a", eventId, "worker-new", Instant.now());
        assertTrue(outbox.lease("tenant-a", "worker-third", Instant.now(), Instant.now().plusSeconds(30), 1).isEmpty());
    }

    @Test
    void retry_releases_lease_and_delays_the_next_delivery() throws Exception {
        UUID eventId = insert("tenant-a", Instant.now().minusSeconds(5), Instant.now().minusSeconds(5));
        Instant now = Instant.now();
        outbox.lease("tenant-a", "worker-a", now, now.plusSeconds(30), 1);
        outbox.retry("tenant-a", eventId, "worker-a", now.plusSeconds(120), "temporary\u0000failure");

        assertTrue(outbox.lease("tenant-a", "worker-b", Instant.now(),
                Instant.now().plusSeconds(30), 1).isEmpty());
        Instant due = now.plusSeconds(121);
        List<InventoryOutbox.Delivery> retried =
                outbox.lease("tenant-a", "worker-b", due, due.plusSeconds(30), 1);
        assertEquals(1, retried.size());
        assertEquals(2, retried.getFirst().attemptCount());
    }

    @Test
    void worker_cannot_acknowledge_or_retry_an_event_it_does_not_own() throws Exception {
        UUID eventId = insert("tenant-a", Instant.now().minusSeconds(5), Instant.now().minusSeconds(5));
        Instant now = Instant.now();
        outbox.lease("tenant-a", "worker-a", now, now.plusSeconds(30), 1);

        assertThrows(IllegalStateException.class,
                () -> outbox.acknowledge("tenant-a", eventId, "worker-b", Instant.now()));
        assertThrows(IllegalStateException.class,
                () -> outbox.retry("tenant-a", eventId, "worker-b", Instant.now().plusSeconds(10), "no"));
    }

    private UUID insert(String tenant, Instant occurredAt, Instant availableAt) throws Exception {
        UUID eventId = UUID.randomUUID();
        String sql = """
                INSERT INTO inventory_outbox_events(
                    tenant_id, event_id, aggregate_type, aggregate_id, event_type,
                    event_version, payload, occurred_at, available_at
                ) VALUES (?, ?, 'InventoryItem', 'item-1', 'inventory.stock.received', 1,
                          '{"quantity":2}', ?, ?)
                """;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenant);
            statement.setObject(2, eventId);
            statement.setTimestamp(3, Timestamp.from(occurredAt));
            statement.setTimestamp(4, Timestamp.from(availableAt));
            statement.executeUpdate();
        }
        return eventId;
    }
}
