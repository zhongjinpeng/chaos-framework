package com.chaos.examples.mall.inventory.application.service;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.domain.model.DomainException;
import com.chaos.examples.mall.inventory.application.result.StockReservationResult;
import com.chaos.examples.mall.inventory.domain.model.skuinventory.SkuInventory;
import com.chaos.examples.mall.inventory.facade.event.StockReleasedEvent;
import com.chaos.examples.mall.inventory.facade.event.StockReservedEvent;
import com.chaos.service.event.DomainEventPublisher;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * 库存应用服务：预占、释放与可用库存查询。
 *
 * <p>库存按租户隔离：键为 {@code 租户 + SKU}，每个租户首次访问某个演示 SKU 时按目录初始化库存，
 * 一个租户的预占不会扣减其他租户的库存。示例使用内存存储，多实例部署或重启后库存与预占记录不共享、不保留，
 * 真实业务应改为持久化仓储。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class InventoryApplicationService {

    /**
     * 演示商品目录：SKU 与每个租户的初始库存。
     */
    private static final Map<String, Integer> DEMO_CATALOG = Map.of(
            "SKU-BOOK-JAVA", 100,
            "SKU-CLOUD-PRO", 50);

    private final Map<String, SkuInventory> stocks = new ConcurrentHashMap<>();

    private final Map<String, ReservationRecord> reservations = new ConcurrentHashMap<>();

    private final DomainEventPublisher domainEventPublisher;

    public InventoryApplicationService(DomainEventPublisher domainEventPublisher) {
        this.domainEventPublisher = domainEventPublisher;
    }

    /**
     * 初始化指定租户的演示库存。
     *
     * @param tenantId 租户 ID
     * @param skuCode SKU 编码
     * @param quantity 初始库存
     */
    public void seedStock(String tenantId, String skuCode, int quantity) {
        stocks.put(key(requireTenant(tenantId), skuCode), new SkuInventory(skuCode, quantity));
    }

    /**
     * 预占库存并发布 {@link StockReservedEvent}。
     *
     * @param tenantId 租户 ID
     * @param skuCode SKU 编码
     * @param quantity 预占数量
     * @return 预占结果
     */
    public StockReservationResult reserve(String tenantId, String skuCode, int quantity) {
        String tenant = requireTenant(tenantId);
        SkuInventory sku = stockOf(tenant, skuCode);
        if (sku == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "商品 SKU 不存在: " + skuCode);
        }
        try {
            int remaining = sku.deduct(quantity);
            String reservationId = "RSV-" + UUID.randomUUID();
            reservations.put(reservationId, new ReservationRecord(tenant, skuCode, quantity));
            domainEventPublisher.publish(StockReservedEvent.of(reservationId, tenant, skuCode, quantity));
            return new StockReservationResult(reservationId, skuCode, quantity, remaining);
        } catch (DomainException ex) {
            throw new BizException(CommonErrorCode.CONFLICT, ex.getMessage());
        }
    }

    /**
     * 释放预占并发布 {@link StockReleasedEvent}；预占不存在时忽略，便于 Saga 补偿重复执行。
     *
     * @param reservationId 预占 ID
     */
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

    /**
     * 查询租户某个 SKU 的可用库存。
     *
     * @param tenantId 租户 ID
     * @param skuCode SKU 编码
     * @return 可用库存，SKU 不存在时为 0
     */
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
