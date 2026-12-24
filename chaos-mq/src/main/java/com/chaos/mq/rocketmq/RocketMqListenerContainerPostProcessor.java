package com.chaos.mq.rocketmq;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.consumer.IdempotentMessageConsumer;
import com.chaos.mq.consumer.MessageConsumer;
import com.chaos.mq.consumer.ReliableMessageConsumerFactory;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.ConsumeOrderlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListener;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.consumer.listener.MessageListenerOrderly;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.support.DefaultRocketMQListenerContainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * 在 RocketMQ 监听容器启动前包装底层监听器，使任意消息体类型的 {@code @RocketMQMessageListener}
 * 自动获得上下文还原与消费幂等。
 *
 * <p>幂等键使用容器的消费组，同一应用内不同消费组订阅同一 topic 互不影响。业务代码已经用
 * {@link ReliableMessageConsumerFactory#wrap} 手工包装时，内层幂等自动让位，不会自锁。
 * 处理失败或消息仍被其他消费者占用时返回稍后重投，由 RocketMQ 按消费组重试策略处理。
 * {@link RocketMqDeadLetterReplayer} 重放的死信带有目标消费组，其他消费组跳过。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RocketMqListenerContainerPostProcessor implements BeanPostProcessor {

    private static final Logger LOGGER = LoggerFactory.getLogger(RocketMqListenerContainerPostProcessor.class);

    private final Supplier<ReliableMessageConsumerFactory> factorySupplier;

    /**
     * 创建容器后置处理器。
     *
     * @param factorySupplier 可靠消费者工厂，首次处理容器时才获取
     */
    public RocketMqListenerContainerPostProcessor(Supplier<ReliableMessageConsumerFactory> factorySupplier) {
        this.factorySupplier = Objects.requireNonNull(factorySupplier, "factorySupplier must not be null");
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof DefaultRocketMQListenerContainer container && container.getConsumer() != null) {
            DefaultMQPushConsumer consumer = container.getConsumer();
            consumer.setMessageListener(
                    wrap(consumer.getMessageListener(), factorySupplier.get(), container.getConsumerGroup()));
        }
        return bean;
    }

    static MessageListener wrap(MessageListener listener, ReliableMessageConsumerFactory factory, String group) {
        if (listener instanceof MessageListenerConcurrently concurrently) {
            return (MessageListenerConcurrently) (messages, context) -> consumeAll(messages, factory, group,
                    message -> concurrently.consumeMessage(List.of(message), context)
                            == ConsumeConcurrentlyStatus.CONSUME_SUCCESS)
                    ? ConsumeConcurrentlyStatus.CONSUME_SUCCESS
                    : ConsumeConcurrentlyStatus.RECONSUME_LATER;
        }
        if (listener instanceof MessageListenerOrderly orderly) {
            return (MessageListenerOrderly) (messages, context) -> consumeAll(messages, factory, group,
                    message -> orderly.consumeMessage(List.of(message), context) == ConsumeOrderlyStatus.SUCCESS)
                    ? ConsumeOrderlyStatus.SUCCESS
                    : ConsumeOrderlyStatus.SUSPEND_CURRENT_QUEUE_A_MOMENT;
        }
        return listener;
    }

    /**
     * 逐条消费；任意一条失败时整批稍后重投，已成功的消息由幂等标记跳过。
     */
    private static boolean consumeAll(List<MessageExt> messages, ReliableMessageConsumerFactory factory, String group,
            Predicate<MessageExt> delegate) {
        for (MessageExt message : messages) {
            if (isReplayForAnotherGroup(message, group)) {
                continue;
            }
            MessageConsumer<byte[]> handler = envelope -> invokeGuarded(envelope, factory, () -> delegate.test(message));
            try {
                factory.withConsumerGroup(group).wrap(handler)
                        .consume(RocketMqMessageConsumerAdapter.toEnvelope(message, body -> body));
            } catch (RedeliverSignal signal) {
                // 底层监听器已记录失败原因
                return false;
            } catch (RuntimeException ex) {
                LOGGER.warn("RocketMQ message will be redelivered, topic={}, msgId={}, reason={}",
                        message.getTopic(), message.getMsgId(), ex.toString());
                return false;
            }
        }
        return true;
    }

    /**
     * 死信重放的消息只应由当初失败的消费组再次处理，其他消费组直接确认。
     */
    private static boolean isReplayForAnotherGroup(MessageExt message, String group) {
        String target = message.getUserProperty(MessageHeaders.REPLAY_TARGET_GROUP);
        return target != null && !target.isBlank() && group != null && !group.isBlank() && !group.equals(target);
    }

    private static void invokeGuarded(MessageEnvelope<byte[]> envelope, ReliableMessageConsumerFactory factory,
            Supplier<Boolean> delegate) {
        // 手工包装使用工厂默认消费组生成键，登记后内层不再重复占位
        String innerKey = IdempotentMessageConsumer.buildBaseKey(
                factory.consumerGroup(), envelope.topic(), envelope.messageId());
        IdempotentMessageConsumer.enterOuterGuard(innerKey);
        try {
            if (!delegate.get()) {
                throw new RedeliverSignal();
            }
        } finally {
            IdempotentMessageConsumer.exitOuterGuard(innerKey);
        }
    }

    private static final class RedeliverSignal extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private RedeliverSignal() {
            super("redeliver", null, false, false);
        }
    }
}
