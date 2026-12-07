package com.chaos.service.event;

import com.chaos.domain.event.IntegrationEvent;

/**
 * 集成事件事务性 Outbox 投递输出端口。
 *
 * <p>使 {@code chaos-service} 在不反向依赖具体消息模块（{@code chaos-mq}）的前提下，
 * 能够将跨服务 {@link IntegrationEvent} 可靠写入本地事务性 Outbox 表。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface IntegrationEventOutboxPort {

    /**
     * 在当前本地数据库事务中将集成事件排入 Outbox 队列。
     *
     * @param destination 目标 Topic / 队列逻辑目的地
     * @param event 跨服务集成事件实例
     */
    void enqueue(String destination, IntegrationEvent event);
}
