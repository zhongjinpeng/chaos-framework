package com.chaos.examples.order.infrastructure.messaging;

import com.chaos.examples.order.api.event.OrderCreatedIntegrationEvent;
import com.chaos.examples.order.domain.event.OrderCreatedEvent;
import com.chaos.service.event.IntegrationEventConverter;
import org.springframework.stereotype.Component;

/**
 * 订单已创建领域事件到对外集成事件的防腐转换器。
 *
 * <p>由框架的 {@code OutboxIntegrationEventRelay} 在业务事务内调用：领域事件转换为
 * {@link OrderCreatedIntegrationEvent} 后写入 Outbox 表，与订单数据同生共死。
 * 应用服务只需调用 {@code relay(aggregate)}，不感知消息格式与主题。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Component
public class OrderCreatedIntegrationEventConverter
        implements IntegrationEventConverter<OrderCreatedEvent, OrderCreatedIntegrationEvent> {

    /**
     * 返回支持的领域事件类型。
     *
     * @return {@link OrderCreatedEvent}
     */
    @Override
    public Class<OrderCreatedEvent> domainEventType() {
        return OrderCreatedEvent.class;
    }

    /**
     * 返回集成事件投递主题。
     *
     * @return {@link OrderCreatedIntegrationEvent#TOPIC}
     */
    @Override
    public String destination() {
        return OrderCreatedIntegrationEvent.TOPIC;
    }

    /**
     * 转换为对外集成事件，沿用领域事件 ID 作为消息幂等键。
     *
     * @param domainEvent 订单已创建领域事件
     * @return 订单已创建集成事件
     */
    @Override
    public OrderCreatedIntegrationEvent convert(OrderCreatedEvent domainEvent) {
        return new OrderCreatedIntegrationEvent(
                domainEvent.eventId(),
                domainEvent.aggregateId(),
                domainEvent.tenantId(),
                domainEvent.buyerId(),
                domainEvent.amount(),
                domainEvent.occurredAt());
    }
}
