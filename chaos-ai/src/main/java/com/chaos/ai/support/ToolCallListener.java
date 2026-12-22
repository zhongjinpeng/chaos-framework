package com.chaos.ai.support;

/**
 * 工具调用监听器，用于审计。同步调用，不要阻塞；抛出的异常会被记录并忽略。
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface ToolCallListener {

    /**
     * 一次调用结束。
     */
    void onToolCall(ToolCallEvent event);
}
