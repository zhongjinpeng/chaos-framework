package com.chaos.mq.rocketmq;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.consumer.MessageConsumer;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.apache.rocketmq.common.message.MessageConst;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.core.RocketMQListener;

/**
 * 把 RocketMQ {@link MessageExt} 还原为 {@link MessageEnvelope} 并交给框架消费者的监听适配器。
 *
 * <p>与 {@link RocketMqMessagePublisher} 的头部约定一致：消息 ID 取 {@code message-id} 用户属性（缺失时取 broker 消息 ID），
 * 标签取消息 tag；RocketMQ 系统属性（{@link MessageConst#STRING_HASH_SET}）不放入信封。</p>
 *
 * <p>消息体为字节数组，由构造时传入的解码函数转换。{@code RocketMQTemplate} 默认把对象消息体写成 JSON，
 * 因此通常传入 {@code bytes -> objectMapper.readValue(bytes, OrderPaidEvent.class)}。
 * 消费者抛出的异常原样抛出，由 RocketMQ 按消费组重试策略稍后重投。</p>
 *
 * <p>用法：业务类标注 {@code @RocketMQMessageListener} 并实现 {@code RocketMQListener<MessageExt>}，
 * 在 {@code onMessage} 中委托给本适配器。</p>
 *
 * @param <T> 消息体类型
 * @author Michael
 * @since 1.0.0
 */
public class RocketMqMessageConsumerAdapter<T> implements RocketMQListener<MessageExt> {

    private final MessageConsumer<T> consumer;

    private final Function<byte[], T> payloadDecoder;

    /**
     * 创建 RocketMQ 监听适配器。
     *
     * @param consumer 框架消费者，通常由 {@code ReliableMessageConsumerFactory#wrap} 生成
     * @param payloadDecoder 消息体解码函数，抛出的异常会让本条消息按消费失败处理
     */
    public RocketMqMessageConsumerAdapter(MessageConsumer<T> consumer, Function<byte[], T> payloadDecoder) {
        this.consumer = Objects.requireNonNull(consumer, "consumer must not be null");
        this.payloadDecoder = Objects.requireNonNull(payloadDecoder, "payloadDecoder must not be null");
    }

    /**
     * 还原消息信封并消费。
     *
     * @param message RocketMQ 消息
     */
    @Override
    public void onMessage(MessageExt message) {
        consumer.consume(toEnvelope(message, payloadDecoder));
    }

    /**
     * 把 RocketMQ 消息还原为消息信封。
     *
     * @param message RocketMQ 消息
     * @param payloadDecoder 消息体解码函数
     * @param <T> 消息体类型
     * @return 消息信封
     */
    public static <T> MessageEnvelope<T> toEnvelope(MessageExt message, Function<byte[], T> payloadDecoder) {
        Objects.requireNonNull(message, "message must not be null");
        Map<String, String> headers = new LinkedHashMap<>();
        Map<String, String> properties = message.getProperties();
        if (properties != null) {
            properties.forEach((name, value) -> {
                if (!MessageConst.STRING_HASH_SET.contains(name)) {
                    headers.put(name, value);
                }
            });
        }
        String messageId = headers.remove(MessageHeaders.MESSAGE_ID);
        if (messageId == null || messageId.isBlank()) {
            messageId = message.getMsgId();
        }
        headers.remove(MessageHeaders.MESSAGE_TAG);
        Instant createdAt = message.getBornTimestamp() > 0 ? Instant.ofEpochMilli(message.getBornTimestamp()) : null;
        T payload = message.getBody() == null ? null : payloadDecoder.apply(message.getBody());
        return new MessageEnvelope<>(messageId, message.getTopic(), message.getTags(), payload, headers, createdAt);
    }
}
