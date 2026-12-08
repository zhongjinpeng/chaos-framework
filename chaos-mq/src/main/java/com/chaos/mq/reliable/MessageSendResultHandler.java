package com.chaos.mq.reliable;

/**
 * MQ 发送确认结果处理端口。
 *
 * @author Michael
 * @since 1.0.0
 * @deprecated 框架从未调用该端口。发送失败请注册 {@link DeadLetterMessageHandler}，发送结果统计请使用
 *     {@code chaos.mq.outbox.dispatched} 指标。
 */
@Deprecated(since = "1.0.0", forRemoval = true)
@FunctionalInterface
public interface MessageSendResultHandler {

    /**
     * 处理发送确认结果。
     */
    void handle(MessageSendResult result);
}
