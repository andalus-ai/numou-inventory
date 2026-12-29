package tech.kayys.numou.inventory.application;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.inventory.application.command.ReserveProductInventoryCommand;
import tech.kayys.numou.inventory.domain.catalog.InventoryProductLink;
import tech.kayys.numou.inventory.domain.catalog.ProductReference;
import tech.kayys.numou.inventory.domain.inventory.*;
import tech.kayys.numou.inventory.domain.reservation.InventoryReservation;
import tech.kayys.numou.inventory.domain.reservation.ReservationStatus;
import tech.kayys.numou.inventory.spi.InventoryProductLinkRepository;
import tech.kayys.numou.inventory.spi.InventoryRepository;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ProductInventoryReservationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

    @Test
    void validatesCanonicalProductLinkAndCreatesTenantScopedReservation() {
        ItemId itemId = ItemId.of("item-espresso-1");
        WarehouseId warehouseId = WarehouseId.of("warehouse-1");
        ProductReference product = ProductReference.of("product-coffee-1");
        AtomicReference<InventoryCommandKey> commandKey = new AtomicReference<>();
        InventoryProductLinkRepository links = links("tenant-a", itemId, product);
        TenantScopedInventoryService inventory = new TenantScopedInventoryService(tenant -> repository((method, args) -> {
            if (method.equals("findItem")) return new InventoryItem(itemId, "SKU-1", "Coffee",
                    ValuationMethod.WEIGHTED_AVERAGE, TrackingMethod.NONE, "EA");
            if (method.equals("reserveIfAvailable")) {
                commandKey.set((InventoryCommandKey) args[0]);
                return args[1];
            }
            return null;
        }), Clock.fixed(NOW, ZoneOffset.UTC));
        ProductInventoryReservationService service = new ProductInventoryReservationService(
                links, inventory, () -> "tenant-a", Clock.fixed(NOW, ZoneOffset.UTC));

        InventoryReservation reservation = service.reserve(command(product, itemId, warehouseId,
                "checkout-order-1", NOW.plusSeconds(300)));

        assertEquals("tenant-a", reservation.tenantId());
        assertEquals(itemId, reservation.itemId());
        assertEquals(warehouseId, reservation.warehouseId());
        assertEquals(product, links.findByInventoryItem("tenant-a", itemId).orElseThrow().productReference());
        assertEquals(ReservationStatus.ACTIVE, reservation.status());
        assertEquals(NOW, reservation.createdAt());
        assertEquals("tenant:tenant-a:product-stock-reservation", commandKey.get().scope());
        assertEquals("checkout-order-1", commandKey.get().key());
    }

    @Test
    void rejectsInventoryItemLinkedToAnotherProductBeforeReservation() {
        ItemId itemId = ItemId.of("item-1");
        TenantScopedInventoryService inventory = new TenantScopedInventoryService(tenant -> repository((m, a) -> {
            fail("reservation must not be attempted");
            return null;
        }), Clock.fixed(NOW, ZoneOffset.UTC));
        ProductInventoryReservationService service = new ProductInventoryReservationService(
                links("tenant-a", itemId, ProductReference.of("product-a")),
                inventory, () -> "tenant-a", Clock.fixed(NOW, ZoneOffset.UTC));

        assertThrows(SecurityException.class, () -> service.reserve(command(
                ProductReference.of("product-b"), itemId, WarehouseId.of("warehouse-1"),
                "key-1", NOW.plusSeconds(60))));
    }

    @Test
    void rejectsExpiredReservationBeforeLookingUpStock() {
        AtomicReference<Boolean> lookupCalled = new AtomicReference<>(false);
        InventoryProductLinkRepository links = new InventoryProductLinkRepository() {
            @Override public InventoryProductLink save(InventoryProductLink link) { return link; }
            @Override public InventoryProductLink replace(String tenant, ItemId item, int version, ProductReference replacement) { throw new UnsupportedOperationException(); }
            @Override public Optional<InventoryProductLink> findByInventoryItem(String tenant, ItemId item) {
                lookupCalled.set(true);
                return Optional.empty();
            }
            @Override public java.util.List<InventoryProductLink> findByProductReference(String tenant, ProductReference product) { return java.util.List.of(); }
        };
        var service = new ProductInventoryReservationService(links,
                new TenantScopedInventoryService(tenant -> repository((m, a) -> null)),
                () -> "tenant-a", Clock.fixed(NOW, ZoneOffset.UTC));

        assertThrows(IllegalArgumentException.class, () -> service.reserve(command(
                ProductReference.of("product-a"), ItemId.of("item-1"), WarehouseId.of("warehouse-1"),
                "key-1", NOW)));
        assertFalse(lookupCalled.get());
    }

    @Test
    void rejectsUnitDifferentFromInventoryItemMaster() {
        ItemId itemId = ItemId.of("item-1");
        var service = new ProductInventoryReservationService(
                links("tenant-a", itemId, ProductReference.of("product-a")),
                new TenantScopedInventoryService(tenant -> repository((method, args) -> {
                    if (method.equals("findItem")) return new InventoryItem(itemId, "SKU-1", "Coffee",
                            ValuationMethod.WEIGHTED_AVERAGE, TrackingMethod.NONE, "KG");
                    fail("reservation must not be attempted");
                    return null;
                }), Clock.fixed(NOW, ZoneOffset.UTC)),
                () -> "tenant-a", Clock.fixed(NOW, ZoneOffset.UTC));

        assertThrows(IllegalArgumentException.class, () -> service.reserve(command(
                ProductReference.of("product-a"), itemId, WarehouseId.of("warehouse-1"),
                "key-1", NOW.plusSeconds(60))));
    }

    @Test
    void requiresAuthenticatedTenantContext() {
        var service = new ProductInventoryReservationService(links("tenant-a", ItemId.of("item-1"),
                ProductReference.of("product-a")),
                new TenantScopedInventoryService(tenant -> repository((m, a) -> null)),
                () -> " ", Clock.fixed(NOW, ZoneOffset.UTC));

        assertThrows(SecurityException.class, () -> service.reserve(command(
                ProductReference.of("product-a"), ItemId.of("item-1"), WarehouseId.of("warehouse-1"),
                "key-1", NOW.plusSeconds(60))));
    }

    private static ReserveProductInventoryCommand command(ProductReference product, ItemId item,
            WarehouseId warehouse, String key, Instant expiry) {
        return new ReserveProductInventoryCommand(product, item, warehouse,
                new BigDecimal("2.00"), "EA", "marketplace:seller-order-1", expiry, key);
    }

    private static InventoryProductLinkRepository links(String tenant, ItemId item, ProductReference product) {
        InventoryProductLink link = InventoryProductLink.create(tenant, item, product, NOW);
        return new InventoryProductLinkRepository() {
            @Override public InventoryProductLink save(InventoryProductLink value) { return value; }
            @Override public InventoryProductLink replace(String requestedTenant, ItemId id, int version, ProductReference replacement) { throw new UnsupportedOperationException(); }
            @Override public Optional<InventoryProductLink> findByInventoryItem(String requestedTenant, ItemId id) {
                if (!tenant.equals(requestedTenant) || !item.equals(id)) return Optional.empty();
                return Optional.of(link);
            }
            @Override public java.util.List<InventoryProductLink> findByProductReference(String requestedTenant, ProductReference reference) {
                return tenant.equals(requestedTenant) && product.equals(reference) ? java.util.List.of(link) : java.util.List.of();
            }
        };
    }

    private static InventoryRepository repository(Invocation invocation) {
        return (InventoryRepository) Proxy.newProxyInstance(InventoryRepository.class.getClassLoader(),
                new Class<?>[]{InventoryRepository.class}, (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "toString" -> "ProductReservationTestRepository";
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> null;
                        };
                    }
                    return invocation.invoke(method.getName(), args == null ? new Object[0] : args);
                });
    }

    @FunctionalInterface
    private interface Invocation { Object invoke(String method, Object[] args); }
}
