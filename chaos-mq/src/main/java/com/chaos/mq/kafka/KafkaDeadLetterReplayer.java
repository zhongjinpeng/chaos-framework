package com.chaos.mq.kafka;

import com.chaos.mq.MessageHeaders;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.support.KafkaHeaders;

/**
 * 把 Kafka 死信主题中的消息重新发送到原主题。
 *
 * <p>消息键、消息体与业务头原样保留，消息 ID 不变。重发的消息带有原失败消费组，经
 * {@link ChaosKafkaRecordInterceptor} 消费时其他消费组会跳过。重放进度以独立消费组的位移保存，
 * 只有收到 broker 确认的消息才推进；发送失败时停在该消息，下次从它继续。死信主题中的消息不删除，由主题保留期清理。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class KafkaDeadLetterReplayer {

    private static final String DLT_HEADER_PREFIX = "kafka_dlt-";

    private static final Duration POLL_TIMEOUT = Duration.ofSeconds(1);

    private static final int MAX_EMPTY_POLLS = 5;

    private static final long SEND_TIMEOUT_SECONDS = 10;

    private final Supplier<Consumer<byte[], byte[]>> consumers;

    private final Supplier<Producer<byte[], byte[]>> producers;

    private final String deadLetterSuffix;

    private final ReentrantLock replayLock = new ReentrantLock();

    /**
     * 创建重放器。
     *
     * @param consumers 创建使用独立消费组、关闭自动提交的字节消费者，每次操作后关闭
     * @param producers 创建字节生产者，每次操作后关闭
     * @param deadLetterSuffix 死信主题后缀
     */
    public KafkaDeadLetterReplayer(Supplier<Consumer<byte[], byte[]>> consumers,
            Supplier<Producer<byte[], byte[]>> producers, String deadLetterSuffix) {
        this.consumers = Objects.requireNonNull(consumers, "consumers must not be null");
        this.producers = Objects.requireNonNull(producers, "producers must not be null");
        if (deadLetterSuffix == null || deadLetterSuffix.isBlank()) {
            throw new IllegalArgumentException("deadLetterSuffix must not be blank");
        }
        this.deadLetterSuffix = deadLetterSuffix.trim();
    }

    /**
     * 查询死信主题各分区尚未重放的消息数。
     *
     * @param topic 死信主题
     * @return 分区到待重放条数
     */
    public Map<Integer, Long> pending(String topic) {
        requireDeadLetterTopic(topic);
        try (Consumer<byte[], byte[]> consumer = consumers.get()) {
            Map<Integer, Long> pending = new LinkedHashMap<>();
            ranges(consumer, topic).forEach((partition, range) ->
                    pending.put(partition.partition(), Math.max(0L, range.end() - range.start())));
            return pending;
        }
    }

    /**
     * 重放死信，最多 {@code limit} 条，只处理调用时已存在的消息。
     *
     * @param topic 死信主题，必须以配置的后缀结尾
     * @param limit 最大条数
     * @return 已确认重发的条数
     * @throws IllegalStateException 本实例已有重放在执行，或重发失败
     */
    public int replay(String topic, int limit) {
        requireDeadLetterTopic(topic);
        if (!replayLock.tryLock()) {
            throw new IllegalStateException("another dead letter replay is running");
        }
        try (Consumer<byte[], byte[]> consumer = consumers.get(); Producer<byte[], byte[]> producer = producers.get()) {
            return replay(consumer, producer, topic, limit);
        } finally {
            replayLock.unlock();
        }
    }

    private int replay(Consumer<byte[], byte[]> consumer, Producer<byte[], byte[]> producer, String topic, int limit) {
        Map<TopicPartition, Range> ranges = ranges(consumer, topic);
        consumer.assign(ranges.keySet());
        ranges.forEach((partition, range) -> consumer.seek(partition, range.start()));
        Map<TopicPartition, OffsetAndMetadata> progress = new HashMap<>();
        int replayed = 0;
        int emptyPolls = 0;
        try {
            while (replayed < limit && emptyPolls < MAX_EMPTY_POLLS && hasRemaining(consumer, ranges)) {
                Iterable<ConsumerRecord<byte[], byte[]>> records = consumer.poll(POLL_TIMEOUT);
                boolean empty = true;
                for (ConsumerRecord<byte[], byte[]> record : records) {
                    empty = false;
                    TopicPartition partition = new TopicPartition(record.topic(), record.partition());
                    if (replayed >= limit || record.offset() >= ranges.get(partition).end()) {
                        continue;
                    }
                    send(producer, record);
                    progress.put(partition, new OffsetAndMetadata(record.offset() + 1));
                    replayed++;
                }
                emptyPolls = empty ? emptyPolls + 1 : 0;
            }
            return replayed;
        } finally {
            if (!progress.isEmpty()) {
                consumer.commitSync(progress);
            }
        }
    }

    private static boolean hasRemaining(Consumer<byte[], byte[]> consumer, Map<TopicPartition, Range> ranges) {
        return ranges.entrySet().stream()
                .anyMatch(entry -> consumer.position(entry.getKey()) < entry.getValue().end());
    }

    private Map<TopicPartition, Range> ranges(Consumer<byte[], byte[]> consumer, String topic) {
        List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                .map(info -> new TopicPartition(info.topic(), info.partition())).toList();
        Map<TopicPartition, Long> beginning = consumer.beginningOffsets(partitions);
        Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
        Map<TopicPartition, OffsetAndMetadata> committed = consumer.committed(new java.util.HashSet<>(partitions));
        Map<TopicPartition, Range> ranges = new LinkedHashMap<>();
        for (TopicPartition partition : partitions) {
            OffsetAndMetadata offset = committed.get(partition);
            long first = beginning.get(partition);
            ranges.put(partition, new Range(offset == null ? first : Math.max(first, offset.offset()),
                    end.get(partition)));
        }
        return ranges;
    }

    private void send(Producer<byte[], byte[]> producer, ConsumerRecord<byte[], byte[]> record) {
        String originalTopic = text(record, KafkaHeaders.DLT_ORIGINAL_TOPIC);
        String target = originalTopic != null
                ? originalTopic
                : record.topic().substring(0, record.topic().length() - deadLetterSuffix.length());
        ProducerRecord<byte[], byte[]> outgoing = new ProducerRecord<>(target, record.key(), record.value());
        for (Header header : record.headers()) {
            if (!header.key().startsWith(DLT_HEADER_PREFIX)
                    && !MessageHeaders.REPLAY_TARGET_GROUP.equals(header.key())) {
                outgoing.headers().add(header);
            }
        }
        String group = text(record, KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP);
        if (group != null) {
            outgoing.headers().add(MessageHeaders.REPLAY_TARGET_GROUP, group.getBytes(StandardCharsets.UTF_8));
        }
        try {
            producer.send(outgoing).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("dead letter replay interrupted", ex);
        } catch (ExecutionException | TimeoutException ex) {
            throw new IllegalStateException("failed to replay dead letter " + record.topic() + "-"
                    + record.partition() + "@" + record.offset(), ex);
        }
    }

    private void requireDeadLetterTopic(String topic) {
        if (topic == null || !topic.endsWith(deadLetterSuffix) || topic.length() == deadLetterSuffix.length()) {
            throw new IllegalArgumentException("topic must end with dead letter suffix " + deadLetterSuffix);
        }
    }

    private static String text(ConsumerRecord<byte[], byte[]> record, String name) {
        // 多次进入死信时头部会追加，取最近一次
        Header header = record.headers().lastHeader(name);
        return header == null || header.value() == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private record Range(long start, long end) {
    }
}
