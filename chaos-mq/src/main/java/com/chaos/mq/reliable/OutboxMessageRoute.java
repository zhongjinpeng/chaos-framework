package com.chaos.mq.reliable;

import com.chaos.mq.MessageEnvelope;

/**
 * outbox 消息的本地投递路由：命中的消息在本进程内处理，不发往消息中间件。
 *
 * <p>抛出异常视为投递失败，由 {@link ReliableMessageDispatcher} 退避重试，超过次数进入死信。
 * 投递语义是至少一次；开启并发派发时会被并发调用，实现必须线程安全。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public interface OutboxMessageRoute {

    /**
     * 是否由本路由处理。
     *
     * @param message 消息
     * @return 由本路由处理时返回 {@code true}
     */
    boolean supports(MessageEnvelope<?> message);

    /**
     * 投递消息。
     *
     * @param message 消息
     */
    void deliver(MessageEnvelope<?> message);
}
