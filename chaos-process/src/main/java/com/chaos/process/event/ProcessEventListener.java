package com.chaos.process.event;

/**
 * 流程事件监听器。在流程操作的事务内同步调用，抛出异常会让操作回滚。
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface ProcessEventListener {

    /**
     * 处理事件。
     *
     * @param event 事件
     */
    void onEvent(ProcessEvent event);
}
