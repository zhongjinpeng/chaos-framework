package com.chaos.examples.mall.inventory.facade.event;

import com.chaos.domain.model.DomainEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * 库存预占释放公开领域事件，是 {@link StockReservedEvent} 的对称补偿事件。
 *
 * <p>Saga 补偿或订单取消释放预占库存时发布。订阅了预占事件并据此累计状态的兄弟模块
 * （如 {@code mall-promotion} 的热销计数）必须同时订阅本事件回退，否则补偿后的数据会永久偏大。</p>
 *
 * @param eventId 事件唯一标识
 * @param occurredAt 发生时间
 * @param reservationId 被释放的预占流水号
 * @param tenantId 租户标识
 * @param skuCode 商品编码
 * @param quantity 释放数量
 * @author Michael
 * @since 1.0.0
 */
public record StockReleasedEvent(
        String eventId,
        Instant occurredAt,
        String reservationId,
        String tenantId,
        String skuCode,
        int quantity
) implements DomainEvent {

    /**
     * 返回聚合标识。
     *
     * @return 商品编码
     */
    @Override
    public String aggregateId() {
        return skuCode;
    }

    /**
     * 构造库存释放领域事件。
     *
     * @param reservationId 被释放的预占流水号
     * @param tenantId 租户标识
     * @param skuCode 商品编码
     * @param quantity 释放数量
     * @return 库存释放事件
     */
    public static StockReleasedEvent of(String reservationId, String tenantId, String skuCode, int quantity) {
        return new StockReleasedEvent(
                UUID.randomUUID().toString(),
                Instant.now(),
                reservationId,
                tenantId,
                skuCode,
                quantity);
    }
}
