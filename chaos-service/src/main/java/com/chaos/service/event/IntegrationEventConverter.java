package com.chaos.service.event;

import com.chaos.domain.event.IntegrationEvent;
import com.chaos.domain.model.DomainEvent;

/**
 * 进程内领域事件（{@link DomainEvent}）到跨服务集成事件（{@link IntegrationEvent}）的防腐转换器契约。
 *
 * @param <D> 源领域事件类型
 * @param <I> 目标集成事件类型
 * @author Michael
 * @since 1.0.0
 */
public interface IntegrationEventConverter<D extends DomainEvent, I extends IntegrationEvent> {

    /**
     * 返回支持的源领域事件类型。
     *
     * @return 领域事件 {@link Class}
     */
    Class<D> domainEventType();

    /**
     * 返回目标消息通道/Topic 名称。
     *
     * @return 消息目的地
     */
    String destination();

    /**
     * 将领域事件转换为对外发布的集成事件。
     *
     * @param domainEvent 源领域事件
     * @return 转换后的集成事件
     */
    I convert(D domainEvent);
}
