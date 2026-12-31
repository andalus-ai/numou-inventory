package tech.kayys.numou.inventory.adapter.postgres;

import tech.kayys.numou.inventory.spi.InventoryOutbox;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * PostgreSQL implementation of the Inventory transactional outbox relay.
 *
 * <p>Leasing is a single atomic statement. {@code FOR UPDATE SKIP LOCKED}
 * allows independent relay workers to claim disjoint batches without blocking
 * one another. Expired leases are eligible for reclamation after a worker crash.
 * Every operation is explicitly scoped by tenant.</p>
 *
 * <p>This adapter only manages delivery state. Domain mutations must append
 * their event rows on the same JDBC transaction as the mutation.</p>
 */
public final class PostgresInventoryOutbox implements InventoryOutbox {
    private static final int MAX_BATCH_SIZE = 500;
    private static final int MAX_ERROR_LENGTH = 4_000;

    private final DataSource dataSource;

    public PostgresInventoryOutbox(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "DataSource is required");
    }

    @Override
    public List<Delivery> lease(String tenantId, String workerId, Instant now, Instant leaseUntil, int limit) {
        String tenant = requireText(tenantId, "tenantId", 80);
        String worker = requireText(workerId, "workerId", 200);
        Objects.requireNonNull(now, "now is required");
        Objects.requireNonNull(leaseUntil, "leaseUntil is required");
        if (!leaseUntil.isAfter(now)) {
            throw new IllegalArgumentException("leaseUntil must be after now");
        }
        if (limit < 1 || limit > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_BATCH_SIZE);
        }

        String sql = """
                WITH candidates AS (
                    SELECT tenant_id, event_id
                      FROM inventory_outbox_events
                     WHERE tenant_id = ?
                       AND published_at IS NULL
                       AND available_at <= ?
                       AND (lease_until IS NULL OR lease_until <= ?)
                     ORDER BY available_at, created_at, event_id
                     LIMIT ?
                     FOR UPDATE SKIP LOCKED
                )
                UPDATE inventory_outbox_events AS event
                   SET lease_owner = ?,
                       lease_until = ?,
                       attempt_count = event.attempt_count + 1
                  FROM candidates
                 WHERE event.tenant_id = candidates.tenant_id
                   AND event.event_id = candidates.event_id
                RETURNING event.event_id, event.aggregate_type, event.aggregate_id,
                          event.event_type, event.event_version, event.payload::text,
                          event.occurred_at, event.attempt_count
                """;

        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenant);
            statement.setTimestamp(2, Timestamp.from(now));
            statement.setTimestamp(3, Timestamp.from(now));
            statement.setInt(4, limit);
            statement.setString(5, worker);
            statement.setTimestamp(6, Timestamp.from(leaseUntil));
            try (ResultSet rows = statement.executeQuery()) {
                List<Delivery> deliveries = new ArrayList<>();
                while (rows.next()) {
                    Event event = new Event(
                            tenant,
                            rows.getObject("event_id", UUID.class),
                            rows.getString("aggregate_type"),
                            rows.getString("aggregate_id"),
                            rows.getString("event_type"),
                            rows.getInt("event_version"),
                            rows.getString("payload"),
                            rows.getTimestamp("occurred_at").toInstant());
                    deliveries.add(new Delivery(event, rows.getInt("attempt_count")));
                }
                return List.copyOf(deliveries);
            }
        } catch (SQLException exception) {
            throw persistenceFailure("lease outbox events", exception);
        }
    }

    @Override
    public void acknowledge(String tenantId, UUID eventId, String workerId, Instant publishedAt) {
        String tenant = requireText(tenantId, "tenantId", 80);
        String worker = requireText(workerId, "workerId", 200);
        Objects.requireNonNull(eventId, "eventId is required");
        Objects.requireNonNull(publishedAt, "publishedAt is required");

        String sql = """
                UPDATE inventory_outbox_events
                   SET published_at = ?, lease_owner = NULL, lease_until = NULL, last_error = NULL
                 WHERE tenant_id = ?
                   AND event_id = ?
                   AND published_at IS NULL
                   AND lease_owner = ?
                   AND lease_until > CURRENT_TIMESTAMP
                """;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setTimestamp(1, Timestamp.from(publishedAt));
            statement.setString(2, tenant);
            statement.setObject(3, eventId);
            statement.setString(4, worker);
            statement.setTimestamp(5, Timestamp.from(publishedAt));
            requireSingleRow(statement.executeUpdate(), "acknowledge", eventId);
        } catch (SQLException exception) {
            throw persistenceFailure("acknowledge outbox event", exception);
        }
    }

    @Override
    public void retry(String tenantId, UUID eventId, String workerId, Instant availableAt, String error) {
        String tenant = requireText(tenantId, "tenantId", 80);
        String worker = requireText(workerId, "workerId", 200);
        Objects.requireNonNull(eventId, "eventId is required");
        Objects.requireNonNull(availableAt, "availableAt is required");
        String diagnostic = sanitizeError(error);

        String sql = """
                UPDATE inventory_outbox_events
                   SET available_at = ?, lease_owner = NULL, lease_until = NULL, last_error = ?
                 WHERE tenant_id = ?
                   AND event_id = ?
                   AND published_at IS NULL
                   AND lease_owner = ?
                   AND lease_until > CURRENT_TIMESTAMP
                """;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setTimestamp(1, Timestamp.from(availableAt));
            if (diagnostic == null) statement.setNull(2, Types.VARCHAR);
            else statement.setString(2, diagnostic);
            statement.setString(3, tenant);
            statement.setObject(4, eventId);
            statement.setString(5, worker);
            requireSingleRow(statement.executeUpdate(), "schedule retry for", eventId);
        } catch (SQLException exception) {
            throw persistenceFailure("schedule outbox retry", exception);
        }
    }

    private static String requireText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field + " is required");
        String normalized = value.trim();
        if (normalized.isEmpty() || normalized.length() > maxLength) {
            throw new IllegalArgumentException(field + " must contain 1.." + maxLength + " characters");
        }
        return normalized;
    }

    private static String sanitizeError(String error) {
        if (error == null || error.isBlank()) return null;
        StringBuilder safe = new StringBuilder(Math.min(error.length(), MAX_ERROR_LENGTH));
        for (int i = 0; i < error.length() && safe.length() < MAX_ERROR_LENGTH; i++) {
            char character = error.charAt(i);
            if (character == '\n' || character == '\r' || character == '\t' || !Character.isISOControl(character)) {
                safe.append(character);
            } else {
                safe.append(' ');
            }
        }
        return safe.toString();
    }

    private static void requireSingleRow(int updated, String operation, UUID eventId) {
        if (updated != 1) {
            throw new IllegalStateException("Cannot " + operation + " outbox event " + eventId
                    + ": event is missing, already published, lease expired, or owned by another worker");
        }
    }

    private static IllegalStateException persistenceFailure(String operation, SQLException cause) {
        return new IllegalStateException("Failed to " + operation, cause);
    }
}
