package com.chaos.examples.order.domain.event;

import com.chaos.domain.model.DomainEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * 订单已创建领域事件。
 *
 * <p>只在订单服务内部流转；对外发布的消息契约是 order-api 中的 {@code OrderCreatedIntegrationEvent}，
 * 主题等消息基础设施概念不属于领域层。</p>
 *
 * @param eventId 事件 ID，转换为集成事件后沿用为 outbox 消息 ID，便于消费端幂等
 * @param aggregateId 订单编号
 * @param tenantId 租户 ID
 * @param buyerId 买家 ID
 * @param amount 订单金额
 * @param occurredAt 发生时间
 * @author Michael
 * @since 1.0.0
 */
public record OrderCreatedEvent(
        String eventId,
        String aggregateId,
        String tenantId,
        String buyerId,
        BigDecimal amount,
        Instant occurredAt
) implements DomainEvent {

    /**
     * 构造订单已创建领域事件。
     */
    public static OrderCreatedEvent of(
            String orderNo, String tenantId, String buyerId, BigDecimal amount, Instant occurredAt) {
        return new OrderCreatedEvent(
                UUID.randomUUID().toString(),
                orderNo,
                tenantId,
                buyerId,
                amount,
                occurredAt);
    }
}
