package com.chaos.service.event;

import com.chaos.domain.model.DomainEvent;
import java.util.Collection;

/**
 * 领域事件发布端口。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface DomainEventPublisher {

    /**
     * 发布单个领域事件。
     *
     * @param event 领域事件
     */
    void publish(DomainEvent event);

    /**
     * 批量发布领域事件。
     *
     * @param events 领域事件集合
     */
    default void publishAll(Collection<? extends DomainEvent> events) {
        events.forEach(this::publish);
    }

    /**
     * 在当前事务内同步发布单个领域事件（不延迟到提交后）。
     *
     * <p>适用于状态历史、审计记录、操作日志等要求与主聚合写入保持同事务原子一致的进程内监听器；
     * 监听器抛出的异常将按原样向上传播以触发当前事务回滚。</p>
     *
     * <p>默认委托给 {@link #publish(DomainEvent)} 以保持对现有实现与函数式接口的向后兼容；
     * 事务感知实现应覆写本方法并在当前事务内立即派发。</p>
     *
     * @param event 领域事件
     * @since 4.4.0
     */
    default void publishInTransaction(DomainEvent event) {
        publish(event);
    }

    /**
     * 在当前事务内同步批量发布领域事件。
     *
     * @param events 领域事件集合
     * @since 4.4.0
     */
    default void publishAllInTransaction(Collection<? extends DomainEvent> events) {
        events.forEach(this::publishInTransaction);
    }
}
