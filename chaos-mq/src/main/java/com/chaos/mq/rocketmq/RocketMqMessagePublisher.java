package com.chaos.mq.rocketmq;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.MessagePublishException;
import com.chaos.mq.MessagePublisher;
import com.chaos.mq.RawJsonPayload;
import java.time.Duration;
import java.util.Objects;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.messaging.support.MessageBuilder;

/**
 * 基于 RocketMQTemplate 的消息发布器。
 *
 * <p>使用 {@code syncSend} 并校验 {@link SendStatus#SEND_OK}。
 * 刷盘超时、从节点不可用等非 OK 状态也按失败处理，由 outbox 重试（消费端幂等保证重复无害）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RocketMqMessagePublisher implements MessagePublisher {

    /**
     * 默认发送确认超时时间。
     */
    public static final Duration DEFAULT_SEND_TIMEOUT = Duration.ofSeconds(10);

    private final RocketMQTemplate rocketMQTemplate;

    private final Duration sendTimeout;

    /**
     * 创建默认 10 秒确认超时的 RocketMQ 消息发布器。
     */
    public RocketMqMessagePublisher(RocketMQTemplate rocketMQTemplate) {
        this(rocketMQTemplate, DEFAULT_SEND_TIMEOUT);
    }

    /**
     * 创建指定确认超时的 RocketMQ 消息发布器。
     */
    public RocketMqMessagePublisher(RocketMQTemplate rocketMQTemplate, Duration sendTimeout) {
        this.rocketMQTemplate = Objects.requireNonNull(rocketMQTemplate, "rocketMQTemplate must not be null");
        this.sendTimeout = sendTimeout == null || sendTimeout.isNegative() || sendTimeout.isZero()
                ? DEFAULT_SEND_TIMEOUT
                : sendTimeout;
    }

    /**
     * 同步发布消息到 RocketMQ topic 或 topic:tag。
     *
     * <p>设置了顺序键（{@link MessageHeaders#ORDERING_KEY}）时使用 {@code syncSendOrderly} 按顺序键选择队列。
     * {@link RawJsonPayload} 载荷按其 JSON 文本发送，RocketMQ 对字符串直接写出字节，不会再编码。</p>
     *
     * @throws MessagePublishException 发送异常或 broker 返回非 SEND_OK
     */
    @Override
    public void publish(MessageEnvelope<?> message) {
        MessageEnvelope<?> tracedMessage = message.withTraceHeaders();
        String destination = tracedMessage.tag() == null || tracedMessage.tag().isBlank()
                ? tracedMessage.topic()
                : tracedMessage.topic() + ":" + tracedMessage.tag();
        Object payload = tracedMessage.payload() instanceof RawJsonPayload raw ? raw.json() : tracedMessage.payload();
        MessageBuilder<Object> builder = MessageBuilder.withPayload(payload);
        tracedMessage.headers().forEach(builder::setHeader);
        builder.setHeader(MessageHeaders.MESSAGE_ID, tracedMessage.messageId());
        SendResult result;
        try {
            String orderingKey = tracedMessage.orderingKey();
            result = orderingKey == null
                    ? rocketMQTemplate.syncSend(destination, builder.build(), sendTimeout.toMillis())
                    : rocketMQTemplate.syncSendOrderly(destination, builder.build(), orderingKey, sendTimeout.toMillis());
        } catch (RuntimeException ex) {
            throw new MessagePublishException("RocketMQ send failed, messageId=" + tracedMessage.messageId()
                    + ": " + ex.getMessage(), ex);
        }
        if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
            throw new MessagePublishException("RocketMQ send not confirmed, messageId=" + tracedMessage.messageId()
                    + ", status=" + (result == null ? "null" : result.getSendStatus()));
        }
    }
}
