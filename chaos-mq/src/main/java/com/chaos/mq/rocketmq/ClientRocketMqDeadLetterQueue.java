package com.chaos.mq.rocketmq;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.rocketmq.client.consumer.DefaultMQPullConsumer;
import org.apache.rocketmq.client.consumer.PullResult;
import org.apache.rocketmq.client.consumer.PullStatus;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.RPCHook;
import org.apache.rocketmq.remoting.protocol.ResponseCode;

/**
 * 基于 rocketmq-client 的死信队列访问实现。
 *
 * <p>读取与位点使用按位点拉取的 {@link DefaultMQPullConsumer}（重放需要精确地从已确认位点读到调用时的队尾，
 * 推模式与 LitePull 的后台拉取做不到）；重发复用应用已有的生产者，沿用它的连接、ACL 与命名空间配置。
 * 拉取消费者由本类创建并在 {@link #close()} 时关闭，生产者归调用方所有。</p>
 *
 * <p>RocketMQ 4.x 的 broker 创建死信 topic 时默认只有写权限，查看与重放前需要用 {@code mqadmin updateTopicPerm}
 * 给 {@code %DLQ%消费组} 加上读权限；5.x 默认可读。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@SuppressWarnings("deprecation")
public class ClientRocketMqDeadLetterQueue implements RocketMqDeadLetterQueue {

    private static final Duration DEFAULT_SEND_TIMEOUT = Duration.ofSeconds(10);

    private final DefaultMQPullConsumer consumer;

    private final DefaultMQProducer producer;

    private final Duration sendTimeout;

    /**
     * 使用已启动的拉取消费者与生产者创建。
     *
     * @param consumer 已启动的拉取消费者，使用独立的重放消费组；关闭本对象时一并关闭
     * @param producer 已启动的生产者，不会被关闭
     * @param sendTimeout 发送确认超时，为 {@code null} 或非正数时使用 10 秒
     */
    public ClientRocketMqDeadLetterQueue(DefaultMQPullConsumer consumer, DefaultMQProducer producer,
            Duration sendTimeout) {
        this.consumer = Objects.requireNonNull(consumer, "consumer must not be null");
        this.producer = Objects.requireNonNull(producer, "producer must not be null");
        this.sendTimeout = sendTimeout == null || sendTimeout.isZero() || sendTimeout.isNegative()
                ? DEFAULT_SEND_TIMEOUT
                : sendTimeout;
    }

    /**
     * 沿用生产者的 NameServer、命名空间与 TLS 配置，创建并启动重放专用的拉取消费者。
     *
     * @param producer 应用已有的生产者（如 {@code RocketMQTemplate.getProducer()}）
     * @param replayGroup 重放进度使用的消费组，不能与业务消费组相同
     * @param rpcHook ACL 钩子，未开启 ACL 时为 {@code null}
     * @param sendTimeout 发送确认超时
     * @return 死信队列访问对象
     * @throws IllegalStateException 拉取消费者启动失败
     */
    public static ClientRocketMqDeadLetterQueue open(DefaultMQProducer producer, String replayGroup, RPCHook rpcHook,
            Duration sendTimeout) {
        Objects.requireNonNull(producer, "producer must not be null");
        if (replayGroup == null || replayGroup.isBlank()) {
            throw new IllegalArgumentException("replayGroup must not be blank");
        }
        DefaultMQPullConsumer consumer = new DefaultMQPullConsumer(replayGroup.trim(), rpcHook);
        consumer.setNamesrvAddr(producer.getNamesrvAddr());
        if (producer.getNamespaceV2() != null) {
            consumer.setNamespaceV2(producer.getNamespaceV2());
        }
        consumer.setUseTLS(producer.isUseTLS());
        consumer.setAccessChannel(producer.getAccessChannel());
        consumer.setInstanceName("chaos-dlq-replay-" + Long.toHexString(System.nanoTime()));
        try {
            consumer.start();
        } catch (MQClientException ex) {
            throw new IllegalStateException("failed to start RocketMQ dead letter pull consumer", ex);
        }
        return new ClientRocketMqDeadLetterQueue(consumer, producer, sendTimeout);
    }

    @Override
    public Collection<MessageQueue> queues(String deadLetterTopic) {
        try {
            return consumer.fetchSubscribeMessageQueues(deadLetterTopic);
        } catch (MQClientException ex) {
            if (isTopicMissing(ex)) {
                return List.of();
            }
            throw new IllegalStateException("failed to list queues of " + deadLetterTopic, ex);
        }
    }

    @Override
    public long minOffset(MessageQueue queue) {
        try {
            return consumer.minOffset(queue);
        } catch (MQClientException ex) {
            throw new IllegalStateException("failed to read min offset of " + queue, ex);
        }
    }

    @Override
    public long maxOffset(MessageQueue queue) {
        try {
            return consumer.maxOffset(queue);
        } catch (MQClientException ex) {
            throw new IllegalStateException("failed to read max offset of " + queue, ex);
        }
    }

    @Override
    public long committedOffset(MessageQueue queue) {
        try {
            return consumer.fetchConsumeOffset(queue, true);
        } catch (MQClientException ex) {
            throw new IllegalStateException("failed to read committed offset of " + queue, ex);
        }
    }

    @Override
    public List<MessageExt> pull(MessageQueue queue, long offset, int maxCount) {
        try {
            PullResult result = consumer.pull(queue, "*", offset, Math.max(1, maxCount));
            if (result == null || result.getPullStatus() != PullStatus.FOUND || result.getMsgFoundList() == null) {
                return List.of();
            }
            return result.getMsgFoundList();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while pulling dead letters from " + queue, ex);
        } catch (Exception ex) {
            throw new IllegalStateException("failed to pull dead letters from " + queue + "@" + offset, ex);
        }
    }

    @Override
    public void commit(Map<MessageQueue, Long> offsets) {
        try {
            for (Map.Entry<MessageQueue, Long> entry : offsets.entrySet()) {
                consumer.updateConsumeOffset(entry.getKey(), entry.getValue());
                consumer.getOffsetStore().persist(entry.getKey());
            }
        } catch (MQClientException ex) {
            throw new IllegalStateException("failed to commit dead letter replay offsets", ex);
        }
    }

    @Override
    public void send(Message message) {
        SendResult result;
        try {
            result = producer.send(message, sendTimeout.toMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while replaying dead letter", ex);
        } catch (Exception ex) {
            throw new IllegalStateException("RocketMQ send failed: " + ex.getMessage(), ex);
        }
        SendStatus status = result == null ? null : result.getSendStatus();
        // 与 RocketMqMessagePublisher 一致：消息已写入主节点即视为成功，避免重放产生重复。
        if (status != SendStatus.SEND_OK && status != SendStatus.FLUSH_SLAVE_TIMEOUT
                && status != SendStatus.SLAVE_NOT_AVAILABLE) {
            throw new IllegalStateException("RocketMQ send not confirmed, status=" + status);
        }
    }

    @Override
    public void close() {
        consumer.shutdown();
    }

    private static boolean isTopicMissing(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof MQClientException client && client.getResponseCode() == ResponseCode.TOPIC_NOT_EXIST) {
                return true;
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return false;
    }
}
