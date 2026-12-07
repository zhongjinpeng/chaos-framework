package com.chaos.mq.consumer;

import com.chaos.mq.MessageEnvelope;

/**
 * 标准消息消费端口。
 *
 * @param <T> 消息体类型
 * @author Michael
 * @since 1.0.0
 */
public interface MessageConsumer<T> {

    /**
     * 消费消息信封。
     */
    void consume(MessageEnvelope<T> message);
}
