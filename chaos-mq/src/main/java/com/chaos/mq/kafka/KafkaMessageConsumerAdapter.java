package com.chaos.mq.kafka;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.consumer.MessageConsumer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.listener.MessageListener;

/**
 * 把 Kafka {@link ConsumerRecord} 还原为 {@link MessageEnvelope} 并交给框架消费者的监听适配器。
 *
 * <p>与 {@link KafkaMessagePublisher} 的头部约定一致：消息 ID 取 {@code message-id} 头（缺失时取 record key），
 * 标签取 {@code message-tag} 头，其余头按 UTF-8 解码后原样放入信封，供上下文还原使用。</p>
 *
 * <p>用法：在 {@code @KafkaListener} 方法中调用 {@link #onMessage(ConsumerRecord)}，或注册为监听容器的
 * {@link MessageListener}。消费者抛出的异常（包括 {@code MessageRetryLaterException}）原样抛出，
 * 由 Kafka 容器的错误处理器重试或转入死信 topic。</p>
 *
 * @param <T> 消息体类型，由 Kafka 消费端反序列化器决定
 * @author Michael
 * @since 1.0.0
 */
public class KafkaMessageConsumerAdapter<T> implements MessageListener<String, T> {

    private final MessageConsumer<T> consumer;

    /**
     * 创建 Kafka 监听适配器。
     *
     * @param consumer 框架消费者，通常由 {@code ReliableMessageConsumerFactory#wrap} 生成
     */
    public KafkaMessageConsumerAdapter(MessageConsumer<T> consumer) {
        this.consumer = Objects.requireNonNull(consumer, "consumer must not be null");
    }

    /**
     * 还原消息信封并消费。
     *
     * @param record Kafka 消息
     */
    @Override
    public void onMessage(ConsumerRecord<String, T> record) {
        consumer.consume(toEnvelope(record));
    }

    /**
     * 把 Kafka 消息还原为消息信封。
     *
     * @param record Kafka 消息
     * @param <T> 消息体类型
     * @return 消息信封
     */
    public static <T> MessageEnvelope<T> toEnvelope(ConsumerRecord<String, T> record) {
        Objects.requireNonNull(record, "record must not be null");
        Map<String, String> headers = new LinkedHashMap<>();
        for (Header header : record.headers()) {
            if (header.value() != null) {
                // 同名头以最后一个为准，与发布端 remove + add 的写法一致。
                headers.put(header.key(), new String(header.value(), StandardCharsets.UTF_8));
            }
        }
        String messageId = headers.remove(MessageHeaders.MESSAGE_ID);
        if (messageId == null || messageId.isBlank()) {
            messageId = fallbackMessageId(record);
        }
        String tag = headers.remove(MessageHeaders.MESSAGE_TAG);
        Instant createdAt = record.timestamp() > 0 ? Instant.ofEpochMilli(record.timestamp()) : null;
        return new MessageEnvelope<>(messageId, record.topic(), tag, record.value(), headers, createdAt);
    }

    /**
     * 没有 {@code message-id} 头（非框架生产者，如第三方系统、CDC）时的消息标识：{@code kafka:<topic>-<partition>@<offset>}。
     *
     * <p>不能用 record key：key 是分区 / 顺序键，同一业务键的多条消息共用一个 key，用它做幂等键会把后续消息当作重复静默丢弃，
     * key 为空时又无法消费。分区位移对同一条消息的重投保持不变，且在 topic 内唯一。</p>
     *
     * <p>注意：topic 删除重建、分区数据被截断后位移会从头复用，此时幂等记录尚未过期的位移上的新消息会被当作重复丢弃。
     * 重建 topic 后应清理对应的幂等记录（或等其过期）再恢复消费；需要跨重建稳定的标识时，由生产者写入 {@code message-id} 头。</p>
     *
     * @param record Kafka 消息
     * @return 消息标识
     */
    static String fallbackMessageId(ConsumerRecord<?, ?> record) {
        return "kafka:" + record.topic() + "-" + record.partition() + "@" + record.offset();
    }
}
