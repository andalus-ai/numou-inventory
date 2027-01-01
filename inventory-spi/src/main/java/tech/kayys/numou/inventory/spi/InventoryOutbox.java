package tech.kayys.numou.inventory.spi;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Durable Inventory outbox persistence contract.
 *
 * <p>Writers append events on the same database transaction/connection as the
 * stock mutation. Relays lease pending rows and acknowledge or reschedule them.
 * Delivery is at-least-once; consumers must deduplicate by {@code eventId}.</p>
 */
public interface InventoryOutbox {
    record Event(
            String tenantId,
            UUID eventId,
            String aggregateType,
            String aggregateId,
            String eventType,
            int eventVersion,
            String payloadJson,
            Instant occurredAt) {
        public Event {
            Objects.requireNonNull(tenantId, "tenantId is required");
            Objects.requireNonNull(eventId, "eventId is required");
            Objects.requireNonNull(aggregateType, "aggregateType is required");
            Objects.requireNonNull(aggregateId, "aggregateId is required");
            Objects.requireNonNull(eventType, "eventType is required");
            Objects.requireNonNull(payloadJson, "payloadJson is required");
            Objects.requireNonNull(occurredAt, "occurredAt is required");
            if (tenantId.isBlank() || aggregateType.isBlank() || aggregateId.isBlank()
                    || eventType.isBlank() || eventVersion < 1 || payloadJson.isBlank()) {
                throw new IllegalArgumentException("Outbox event fields must be non-blank and version positive");
            }
        }
    }

    record Delivery(Event event, int attemptCount) {
        public Delivery {
            Objects.requireNonNull(event, "event is required");
            if (attemptCount < 0) throw new IllegalArgumentException("attemptCount must not be negative");
        }
    }

    /** Atomically leases a bounded batch; leases must be tenant-scoped and use SKIP LOCKED. */
    List<Delivery> lease(String tenantId, String workerId, Instant now, Instant leaseUntil, int limit);

    /** Acknowledges only a row currently leased by this worker. */
    void acknowledge(String tenantId, UUID eventId, String workerId, Instant publishedAt);

    /** Releases the lease and schedules a retry with a sanitized diagnostic. */
    void retry(String tenantId, UUID eventId, String workerId, Instant availableAt, String error);
}
