package com.chaos.mq.rocketmq;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.MessagePublishException;
import com.chaos.mq.MessagePublisher;
import com.chaos.mq.RawJsonPayload;
import com.chaos.mq.context.ContextHeaderSigner;
import java.time.Duration;
import java.util.Objects;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.support.MessageBuilder;

/**
 * 基于 RocketMQTemplate 的消息发布器。
 *
 * <p>使用 {@code syncSend} 并校验发送状态：{@link SendStatus#SEND_OK} 视为成功；
 * {@link SendStatus#FLUSH_SLAVE_TIMEOUT}、{@link SendStatus#SLAVE_NOT_AVAILABLE} 时消息已写入主节点并会被消费，
 * 同样视为已发送并记录告警（重试只会产生重复消息）；{@link SendStatus#FLUSH_DISK_TIMEOUT} 等其余状态按失败处理，
 * 由 outbox 重试（消费端幂等保证重复无害）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RocketMqMessagePublisher implements MessagePublisher {

    private static final Logger log = LoggerFactory.getLogger(RocketMqMessagePublisher.class);

    /**
     * 默认发送确认超时时间。
     */
    public static final Duration DEFAULT_SEND_TIMEOUT = Duration.ofSeconds(10);

    private final RocketMQTemplate rocketMQTemplate;

    private final Duration sendTimeout;

    private volatile ContextHeaderSigner contextHeaderSigner;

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
     * 设置上下文消息头签名器：发布时给消息头里的租户 / 用户签名，消费端验签通过才还原。
     *
     * <p>消息已带签名（outbox 写入时已签）时保持原签名。</p>
     *
     * @param contextHeaderSigner 签名器；为 {@code null} 时不签名
     * @return 当前发布器
     * @since 4.4.0
     */
    public RocketMqMessagePublisher setContextHeaderSigner(ContextHeaderSigner contextHeaderSigner) {
        this.contextHeaderSigner = contextHeaderSigner;
        return this;
    }

    /**
     * 同步发布消息到 RocketMQ topic 或 topic:tag。
     *
     * <p>设置了顺序键（{@link MessageHeaders#ORDERING_KEY}）时使用 {@code syncSendOrderly} 按顺序键选择队列。
     * {@link RawJsonPayload} 载荷按其 JSON 文本发送，RocketMQ 对字符串直接写出字节，不会再编码。</p>
     *
     * @throws MessagePublishException 发送异常，或 broker 返回的状态不能确认消息已写入主节点
     */
    @Override
    public void publish(MessageEnvelope<?> message) {
        ContextHeaderSigner signer = contextHeaderSigner;
        MessageEnvelope<?> tracedMessage = signer == null
                ? message.withTraceHeaders()
                : signer.sign(message.withTraceHeaders());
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
        SendStatus status = result == null ? null : result.getSendStatus();
        if (status == SendStatus.SEND_OK) {
            return;
        }
        if (status == SendStatus.FLUSH_SLAVE_TIMEOUT || status == SendStatus.SLAVE_NOT_AVAILABLE) {
            // 消息已写入主节点并会被消费者收到，只是从节点同步未确认。此时重试必然产生重复消息，
            // 因此按已发送处理，把副本风险留给告警。
            log.warn("RocketMQ message stored on master but replication not confirmed, messageId={}, status={}, "
                    + "msgId={}", tracedMessage.messageId(), status, result.getMsgId());
            return;
        }
        throw new MessagePublishException("RocketMQ send not confirmed, messageId=" + tracedMessage.messageId()
                + ", status=" + (status == null ? "null" : status));
    }
}
