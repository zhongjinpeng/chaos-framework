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
 * @author Michael
 * @since 1.0.0
 */
@Service
public class InventoryFacadeImpl implements InventoryFacade {

    private final Map<String, SkuInventory> stocks = new ConcurrentHashMap<>();

    private final Map<String, ReservationRecord> reservations = new ConcurrentHashMap<>();

    private final DomainEventPublisher domainEventPublisher;

    public InventoryFacadeImpl(DomainEventPublisher domainEventPublisher) {
        this.domainEventPublisher = domainEventPublisher;
        stocks.put("SKU-BOOK-JAVA", new SkuInventory("SKU-BOOK-JAVA", 100));
        stocks.put("SKU-CLOUD-PRO", new SkuInventory("SKU-CLOUD-PRO", 50));
    }

    /**
     * 初始化演示库存。
     */
    public void seedStock(String skuCode, int quantity) {
        stocks.put(skuCode, new SkuInventory(skuCode, quantity));
    }

    @Override
    public StockReservationDTO reserve(ReserveStockCommand command) {
        SkuInventory sku = stocks.get(command.skuCode());
        if (sku == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "商品 SKU 不存在: " + command.skuCode());
        }
        try {
            int remaining = sku.deduct(command.quantity());
            String reservationId = "RSV-" + UUID.randomUUID();
            reservations.put(reservationId,
                    new ReservationRecord(command.tenantId(), command.skuCode(), command.quantity()));
            domainEventPublisher.publish(StockReservedEvent.of(
                    reservationId, command.tenantId(), command.skuCode(), command.quantity()));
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
            SkuInventory sku = stocks.get(removed.skuCode());
            if (sku != null) {
                sku.restore(removed.quantity());
                // 与预占事件对称发布，让基于预占事件累计状态的订阅方能够回退
                domainEventPublisher.publish(StockReleasedEvent.of(
                        reservationId, removed.tenantId(), removed.skuCode(), removed.quantity()));
            }
        }
    }

    @Override
    public int availableQuantity(String skuCode) {
        SkuInventory sku = stocks.get(skuCode);
        return sku == null ? 0 : sku.available();
    }

    private record ReservationRecord(String tenantId, String skuCode, int quantity) {
    }
}
