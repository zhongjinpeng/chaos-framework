package com.chaos.process.event;

import com.chaos.process.ProcessInstance;

/**
 * 流程事件。在流程操作的事务内、状态写入之后同步发布：监听器抛出异常会让该操作回滚，
 * 因此业务可以在监听器中更新单据状态，与流程推进保持原子性。
 *
 * <p>Spring 应用中由自动装配转发为 Spring 事件，业务使用 {@code @EventListener} 或
 * {@code @TransactionalEventListener} 监听具体事件类型。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public sealed interface ProcessEvent permits ProcessStartedEvent, ProcessTaskCreatedEvent, ProcessTaskCompletedEvent, ProcessTaskAssignedEvent,
        ProcessTaskOverdueEvent, ProcessCompletedEvent, ProcessCancelledEvent {

    /**
     * 事件所属实例（事件发生后的快照）。
     *
     * @return 实例
     */
    ProcessInstance instance();
}
