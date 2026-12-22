package com.chaos.mq.inbox;

import com.chaos.core.annotation.Beta;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.consumer.MessageConsumer;
import java.util.Objects;

/**
 * 用 Inbox 去重的消息消费者包装器：登记与业务写入在同一事务内提交。
 *
 * @param <T> 消息体类型
 * @author Michael
 * @since 4.4.0
 */
@Beta
public class InboxMessageConsumer<T> implements MessageConsumer<T> {

    private final MessageConsumer<T> delegate;

    private final InboxTemplate inbox;

    private final String consumerGroup;

    /**
     * 创建 Inbox 消费者。
     *
     * @param delegate 业务消费者
     * @param inbox Inbox 模板
     * @param consumerGroup 消费组
     */
    public InboxMessageConsumer(MessageConsumer<T> delegate, InboxTemplate inbox, String consumerGroup) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.inbox = Objects.requireNonNull(inbox, "inbox must not be null");
        this.consumerGroup = consumerGroup == null ? "" : consumerGroup.trim();
    }

    /**
     * 首次收到的消息在事务内交给业务处理，重复消息直接返回（即确认消费）。
     */
    @Override
    public void consume(MessageEnvelope<T> message) {
        inbox.executeOnce(consumerGroup, message, () -> delegate.consume(message));
    }
}
