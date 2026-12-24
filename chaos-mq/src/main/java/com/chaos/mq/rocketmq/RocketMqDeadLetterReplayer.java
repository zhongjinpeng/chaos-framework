package com.chaos.mq.rocketmq;

import com.chaos.mq.MessageHeaders;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.apache.rocketmq.common.MixAll;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageConst;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;

/**
 * 查看 RocketMQ 消费组的死信队列（{@code %DLQ%消费组}），并把死信重新发送到原 topic。
 *
 * <p>与 {@link com.chaos.mq.kafka.KafkaDeadLetterReplayer} 的语义一致：消息体、标签、业务键与业务消息头原样保留，
 * 框架消息 ID 不变；重发的消息带有原失败消费组（{@link MessageHeaders#REPLAY_TARGET_GROUP}），其他消费组经
 * {@link RocketMqListenerContainerPostProcessor} 消费时会跳过。重放进度以独立消费组的位点保存，只有 broker 确认写入的消息
 * 才推进；发送失败时停在该消息，下次从它继续。死信队列里的消息不删除，由 broker 的保留期清理。</p>
 *
 * <p>原 topic 取自 broker 写入死信时记录的 {@code DLQ_ORIGIN_TOPIC}（5.x）或 {@code RETRY_TOPIC} 属性；
 * 两者都没有的消息无法确定去向，重放在该消息处失败。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class RocketMqDeadLetterReplayer {

    private static final int PULL_BATCH = 32;

    private final Supplier<RocketMqDeadLetterQueue> queues;

    private final ReentrantLock replayLock = new ReentrantLock();

    /**
     * 创建重放器。
     *
     * @param queues 创建死信队列访问客户端，每次操作后关闭
     */
    public RocketMqDeadLetterReplayer(Supplier<RocketMqDeadLetterQueue> queues) {
        this.queues = Objects.requireNonNull(queues, "queues must not be null");
    }

    /**
     * 死信消息摘要。
     *
     * @param queue 所在队列（{@code broker:queueId}）
     * @param offset 队列位点
     * @param messageId 框架消息 ID；发布方未写入时为 RocketMQ 原始消息 ID
     * @param originalTopic 原 topic；无法确定时为 {@code null}
     * @param tags 消息标签
     * @param keys 业务键
     * @param reconsumeTimes 已重试次数
     * @param bornAt 消息产生时间
     * @param storedAt 进入死信队列的时间
     */
    public record DeadLetter(String queue, long offset, String messageId, String originalTopic, String tags,
            String keys, int reconsumeTimes, Instant bornAt, Instant storedAt) {
    }

    /**
     * 查询消费组死信队列各队列尚未重放的消息数。
     *
     * @param consumerGroup 消费组
     * @return 队列（{@code broker:queueId}）到待重放条数；消费组没有死信时为空
     */
    public Map<String, Long> pending(String consumerGroup) {
        String topic = deadLetterTopic(consumerGroup);
        try (RocketMqDeadLetterQueue client = queues.get()) {
            Map<String, Long> pending = new LinkedHashMap<>();
            ranges(client, topic).forEach((queue, range) ->
                    pending.put(queueName(queue), Math.max(0L, range.end() - range.start())));
            return pending;
        }
    }

    /**
     * 查看尚未重放的死信，不推进重放进度。
     *
     * @param consumerGroup 消费组
     * @param limit 最多返回条数
     * @return 死信摘要，按队列、位点排序
     */
    public List<DeadLetter> peek(String consumerGroup, int limit) {
        String topic = deadLetterTopic(consumerGroup);
        List<DeadLetter> result = new ArrayList<>();
        try (RocketMqDeadLetterQueue client = queues.get()) {
            for (Map.Entry<MessageQueue, Range> entry : ranges(client, topic).entrySet()) {
                long offset = entry.getValue().start();
                while (result.size() < limit && offset < entry.getValue().end()) {
                    List<MessageExt> batch = client.pull(entry.getKey(), offset,
                            Math.min(PULL_BATCH, limit - result.size()));
                    if (batch.isEmpty()) {
                        break;
                    }
                    for (MessageExt message : batch) {
                        if (result.size() < limit && message.getQueueOffset() < entry.getValue().end()) {
                            result.add(summary(entry.getKey(), message));
                        }
                        offset = message.getQueueOffset() + 1;
                    }
                }
            }
        }
        return result;
    }

    /**
     * 重放死信，最多 {@code limit} 条，只处理调用时已存在的消息。
     *
     * @param consumerGroup 产生死信的消费组
     * @param limit 最大条数
     * @return 已确认重发的条数
     * @throws IllegalStateException 本实例已有重放在执行，或某条消息重发失败（此前已确认的进度会保存）
     */
    public int replay(String consumerGroup, int limit) {
        String topic = deadLetterTopic(consumerGroup);
        if (!replayLock.tryLock()) {
            throw new IllegalStateException("another dead letter replay is running");
        }
        try (RocketMqDeadLetterQueue client = queues.get()) {
            return replay(client, topic, consumerGroup.trim(), limit);
        } finally {
            replayLock.unlock();
        }
    }

    private int replay(RocketMqDeadLetterQueue client, String topic, String consumerGroup, int limit) {
        Map<MessageQueue, Long> progress = new LinkedHashMap<>();
        int replayed = 0;
        try {
            for (Map.Entry<MessageQueue, Range> entry : ranges(client, topic).entrySet()) {
                long offset = entry.getValue().start();
                while (replayed < limit && offset < entry.getValue().end()) {
                    List<MessageExt> batch = client.pull(entry.getKey(), offset, Math.min(PULL_BATCH, limit - replayed));
                    if (batch.isEmpty()) {
                        break;
                    }
                    for (MessageExt message : batch) {
                        if (replayed >= limit || message.getQueueOffset() >= entry.getValue().end()) {
                            break;
                        }
                        send(client, message, consumerGroup);
                        offset = message.getQueueOffset() + 1;
                        progress.put(entry.getKey(), offset);
                        replayed++;
                    }
                }
            }
            return replayed;
        } finally {
            if (!progress.isEmpty()) {
                client.commit(progress);
            }
        }
    }

    private static void send(RocketMqDeadLetterQueue client, MessageExt deadLetter, String consumerGroup) {
        String originalTopic = originalTopic(deadLetter);
        if (originalTopic == null) {
            throw new IllegalStateException("cannot determine original topic of dead letter " + deadLetter.getMsgId()
                    + " at " + deadLetter.getQueueId() + "@" + deadLetter.getQueueOffset());
        }
        Message outgoing = new Message(originalTopic, deadLetter.getTags(), deadLetter.getKeys(), deadLetter.getBody());
        Map<String, String> properties = deadLetter.getProperties();
        if (properties != null) {
            properties.forEach((name, value) -> {
                // putUserProperty 不接受系统属性名与空白值
                if (!MessageConst.STRING_HASH_SET.contains(name) && !MessageHeaders.REPLAY_TARGET_GROUP.equals(name)
                        && !isBlank(name) && !isBlank(value)) {
                    outgoing.putUserProperty(name, value);
                }
            });
        }
        // 发布方没有写框架消息 ID 时，消费端以 RocketMQ 消息 ID 作为幂等键；重发会生成新的消息 ID，这里固定为原始 ID。
        if (isBlank(outgoing.getUserProperty(MessageHeaders.MESSAGE_ID))) {
            outgoing.putUserProperty(MessageHeaders.MESSAGE_ID, originalMessageId(deadLetter));
        }
        outgoing.putUserProperty(MessageHeaders.REPLAY_TARGET_GROUP, consumerGroup);
        try {
            client.send(outgoing);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("failed to replay dead letter " + deadLetter.getMsgId() + " at "
                    + deadLetter.getQueueId() + "@" + deadLetter.getQueueOffset(), ex);
        }
    }

    private static Map<MessageQueue, Range> ranges(RocketMqDeadLetterQueue client, String topic) {
        Collection<MessageQueue> found = client.queues(topic);
        List<MessageQueue> sorted = new ArrayList<>(found == null ? List.of() : found);
        sorted.sort(Comparator.comparing(MessageQueue::getBrokerName).thenComparingInt(MessageQueue::getQueueId));
        Map<MessageQueue, Range> ranges = new LinkedHashMap<>();
        for (MessageQueue queue : sorted) {
            long first = client.minOffset(queue);
            long committed = client.committedOffset(queue);
            ranges.put(queue, new Range(committed < 0 ? first : Math.max(first, committed), client.maxOffset(queue)));
        }
        return ranges;
    }

    private static DeadLetter summary(MessageQueue queue, MessageExt message) {
        String messageId = message.getUserProperty(MessageHeaders.MESSAGE_ID);
        return new DeadLetter(
                queueName(queue),
                message.getQueueOffset(),
                isBlank(messageId) ? originalMessageId(message) : messageId,
                originalTopic(message),
                message.getTags(),
                message.getKeys(),
                message.getReconsumeTimes(),
                message.getBornTimestamp() > 0 ? Instant.ofEpochMilli(message.getBornTimestamp()) : null,
                message.getStoreTimestamp() > 0 ? Instant.ofEpochMilli(message.getStoreTimestamp()) : null);
    }

    private static String originalTopic(MessageExt message) {
        String topic = message.getProperty(MessageConst.PROPERTY_DLQ_ORIGIN_TOPIC);
        if (isBlank(topic)) {
            topic = message.getProperty(MessageConst.PROPERTY_RETRY_TOPIC);
        }
        return isBlank(topic) || topic.startsWith(MixAll.DLQ_GROUP_TOPIC_PREFIX)
                || topic.startsWith(MixAll.RETRY_GROUP_TOPIC_PREFIX) ? null : topic;
    }

    private static String originalMessageId(MessageExt message) {
        String id = message.getProperty(MessageConst.PROPERTY_DLQ_ORIGIN_MESSAGE_ID);
        if (isBlank(id)) {
            id = message.getProperty(MessageConst.PROPERTY_ORIGIN_MESSAGE_ID);
        }
        return isBlank(id) ? message.getMsgId() : id;
    }

    private static String deadLetterTopic(String consumerGroup) {
        if (isBlank(consumerGroup) || consumerGroup.contains("%")) {
            throw new IllegalArgumentException("consumerGroup must be a plain consumer group name");
        }
        return MixAll.getDLQTopic(consumerGroup.trim());
    }

    private static String queueName(MessageQueue queue) {
        return queue.getBrokerName() + ":" + queue.getQueueId();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record Range(long start, long end) {
    }
}
