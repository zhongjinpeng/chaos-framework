package com.chaos.examples.mall.inventory.facade.event;

import com.chaos.domain.model.DomainEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * 库存预占成功公开领域事件。
 *
 * <p>位于 {@code inventory.facade.event} 公开子包下，供同一服务内的兄弟模块（如 {@code mall-promotion}）
 * 通过进程内事件解耦订阅，而无需暴露库存模块内部领域模型。</p>
 *
 * @param eventId 事件唯一标识
 * @param occurredAt 发生时间
 * @param reservationId 预占流水号
 * @param tenantId 租户标识
 * @param skuCode 商品编码
 * @param quantity 预占数量
 * @author Michael
 * @since 1.0.0
 */
public record StockReservedEvent(
        String eventId,
        Instant occurredAt,
        String reservationId,
        String tenantId,
        String skuCode,
        int quantity
) implements DomainEvent {

    @Override
    public String aggregateId() {
        return skuCode;
    }

    /**
     * 构造库存预占领域事件。
     */
    public static StockReservedEvent of(String reservationId, String tenantId, String skuCode, int quantity) {
        return new StockReservedEvent(
                UUID.randomUUID().toString(),
                Instant.now(),
                reservationId,
                tenantId,
                skuCode,
                quantity);
    }
}
