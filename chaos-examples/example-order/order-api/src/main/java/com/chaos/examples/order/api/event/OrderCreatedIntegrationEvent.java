package com.chaos.examples.order.api.event;

import com.chaos.domain.event.IntegrationEvent;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * 订单已创建集成事件：订单服务对外发布的跨服务消息契约（Published Language）。
 *
 * <p>与服务内部的领域事件 {@code OrderCreatedEvent} 分离：领域事件可以随领域模型自由演进，
 * 本类一旦发布即为对外契约，只能向后兼容地新增字段；破坏性变更必须提升 {@link #schemaVersion()}。
 * 订单服务通过 Outbox 在业务事务内落库后异步投递到 {@link #TOPIC}，消费方以 {@link #eventId()} 做幂等。</p>
 *
 * @param eventId 事件唯一标识，消费端幂等键
 * @param aggregateId 订单编号
 * @param tenantId 租户 ID
 * @param buyerId 买家 ID
 * @param amount 订单金额，单位：元
 * @param occurredAt 订单创建时间
 * @author Michael
 * @since 1.0.0
 */
public record OrderCreatedIntegrationEvent(
        String eventId,
        String aggregateId,
        String tenantId,
        String buyerId,
        BigDecimal amount,
        Instant occurredAt
) implements IntegrationEvent {

    /**
     * 消息主题。
     */
    public static final String TOPIC = "example.order.created";

    /**
     * 事件类型标识，写入消息头 {@code X-Event-Type}。
     */
    public static final String EVENT_TYPE = "order.created";

    /**
     * 返回事件类型标识。
     *
     * @return 固定为 {@link #EVENT_TYPE}
     */
    @Override
    public String eventType() {
        return EVENT_TYPE;
    }
}
