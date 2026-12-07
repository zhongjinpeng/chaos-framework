package com.chaos.service.event;

import com.chaos.domain.event.IntegrationEvent;
import java.util.Collection;
import java.util.Objects;

/**
 * 面向非 DDD 分层服务与应用编排层的跨服务集成事件直接发布接口。
 *
 * <p>分层服务无需构造 {@code AggregateRoot} 或 {@code DomainEvent}，即可在当前本地数据库事务中把
 * {@link IntegrationEvent} 可靠写入 Outbox 队列。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface IntegrationEventPublisher {

    /**
     * 将单个集成事件发布到指定目的地（在当前本地事务中写入 Outbox）。
     *
     * @param destination 目标 Topic / 队列名称
     * @param event 跨服务集成事件
     */
    void publish(String destination, IntegrationEvent event);

    /**
     * 批量将集成事件发布到指定目的地。
     *
     * @param destination 目标 Topic / 队列名称
     * @param events 集成事件集合
     */
    default void publishAll(String destination, Collection<? extends IntegrationEvent> events) {
        Objects.requireNonNull(events, "events must not be null");
        for (IntegrationEvent event : events) {
            publish(destination, event);
        }
    }
}
