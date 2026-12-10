package com.chaos.examples.mall.inventory.application.service;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.domain.model.DomainException;
import com.chaos.examples.mall.inventory.domain.model.skuinventory.SkuInventory;
import com.chaos.examples.mall.inventory.facade.InventoryFacade;
import com.chaos.examples.mall.inventory.facade.command.ReserveStockCommand;
import com.chaos.examples.mall.inventory.facade.dto.StockReservationDTO;
import com.chaos.examples.mall.inventory.facade.event.StockReleasedEvent;
import com.chaos.examples.mall.inventory.facade.event.StockReservedEvent;
import com.chaos.service.event.DomainEventPublisher;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * 库存门面应用层实现。
 *
 * <p>库存按租户隔离：键为 {@code 租户 + SKU}，每个租户首次访问某个演示 SKU 时按目录初始化库存，
 * 一个租户的预占不会扣减其他租户的库存。示例使用内存存储，多实例部署或重启后库存与预占记录不共享、不保留，
 * 真实业务应改为持久化仓储。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class InventoryFacadeImpl implements InventoryFacade {

    /**
     * 演示商品目录：SKU 与每个租户的初始库存。
     */
    private static final Map<String, Integer> DEMO_CATALOG = Map.of(
            "SKU-BOOK-JAVA", 100,
            "SKU-CLOUD-PRO", 50);

    private final Map<String, SkuInventory> stocks = new ConcurrentHashMap<>();

    private final Map<String, ReservationRecord> reservations = new ConcurrentHashMap<>();

    private final DomainEventPublisher domainEventPublisher;

    public InventoryFacadeImpl(DomainEventPublisher domainEventPublisher) {
        this.domainEventPublisher = domainEventPublisher;
    }

    /**
     * 初始化指定租户的演示库存。
     */
    public void seedStock(String tenantId, String skuCode, int quantity) {
        stocks.put(key(requireTenant(tenantId), skuCode), new SkuInventory(skuCode, quantity));
    }

    @Override
    public StockReservationDTO reserve(ReserveStockCommand command) {
        String tenantId = requireTenant(command.tenantId());
        SkuInventory sku = stockOf(tenantId, command.skuCode());
        if (sku == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "商品 SKU 不存在: " + command.skuCode());
        }
        try {
            int remaining = sku.deduct(command.quantity());
            String reservationId = "RSV-" + UUID.randomUUID();
            reservations.put(reservationId,
                    new ReservationRecord(tenantId, command.skuCode(), command.quantity()));
            domainEventPublisher.publish(StockReservedEvent.of(
                    reservationId, tenantId, command.skuCode(), command.quantity()));
            return new StockReservationDTO(reservationId, command.skuCode(), command.quantity(), remaining);
        } catch (DomainException ex) {
            throw new BizException(CommonErrorCode.CONFLICT, ex.getMessage());
        }
    }

    @Override
    public void release(String reservationId) {
        if (reservationId == null || reservationId.isBlank()) {
            return;
        }
        ReservationRecord removed = reservations.remove(reservationId);
        if (removed != null) {
            SkuInventory sku = stocks.get(key(removed.tenantId(), removed.skuCode()));
            if (sku != null) {
                sku.restore(removed.quantity());
                // 与预占事件对称发布，让基于预占事件累计状态的订阅方能够回退
                domainEventPublisher.publish(StockReleasedEvent.of(
                        reservationId, removed.tenantId(), removed.skuCode(), removed.quantity()));
            }
        }
    }

    @Override
    public int availableQuantity(String tenantId, String skuCode) {
        SkuInventory sku = stockOf(requireTenant(tenantId), skuCode);
        return sku == null ? 0 : sku.available();
    }

    private SkuInventory stockOf(String tenantId, String skuCode) {
        String key = key(tenantId, skuCode);
        SkuInventory existing = stocks.get(key);
        if (existing != null) {
            return existing;
        }
        Integer initial = DEMO_CATALOG.get(skuCode);
        return initial == null ? null : stocks.computeIfAbsent(key, ignored -> new SkuInventory(skuCode, initial));
    }

    private static String requireTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "库存操作缺少租户");
        }
        return tenantId;
    }

    private static String key(String tenantId, String skuCode) {
        return tenantId + "/" + skuCode;
    }

    private record ReservationRecord(String tenantId, String skuCode, int quantity) {
    }
}
