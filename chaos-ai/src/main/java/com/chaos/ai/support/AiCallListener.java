package com.chaos.ai.support;

/**
 * 模型调用监听器，用于指标、审计、计费等。由 {@link ObservedChatModel} 在调用结束后同步调用，实现不要阻塞；
 * 抛出的异常会被记录并忽略，不影响调用结果。
 *
 * @author Michael
 * @since 4.1.0
 */
@FunctionalInterface
public interface AiCallListener {

    /**
     * 一次调用结束。
     */
    void onCall(AiCallEvent event);
}
