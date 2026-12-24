package com.chaos.mq.consumer;

import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.mq.MessageEnvelope;
import java.time.Duration;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 带幂等保护的消息消费者包装器。
 *
 * <p>采用 PROCESSING / DONE 两段式标记，而不是“先占位 1 天再处理”：</p>
 * <ul>
 *     <li>PROCESSING 标记 TTL 很短（默认 5 分钟）。进程在处理中崩溃时，标记很快过期，MQ 重投后可以重新处理，消息不会丢；</li>
 *     <li>DONE 标记只在业务成功后写入，保留幂等窗口（默认 1 天）；</li>
 *     <li>并发重复投递时抛出 {@link MessageRetryLaterException}，让 MQ 稍后重投，而不是直接 ack。</li>
 * </ul>
 *
 * <p>完成状态查询通过 {@link IdempotentRepository#exists(String)} 执行无副作用只读探测，
 * 成功后通过 {@link IdempotentRepository#save(String, Duration)} 无条件写入完成标记，彻底消除探测阶段异常导致的丢消息风险。</p>
 *
 * <p>边界：这不是事务性去重。完成标记与业务数据不在同一个事务里，业务成功后标记写入失败会重投并再执行一次；
 * 处理中标记不续期，处理耗时超过 {@code processingTtl} 时另一个消费者可能并发处理同一条消息。两种情况都会打日志。
 * 写数据库的消费者应改用 Inbox（{@code chaos.mq.consumer.inbox.enabled=true}），去重记录与业务数据同事务提交。</p>
 *
 * @param <T> 消息体类型
 * @author Michael
 * @since 1.0.0
 */
public class IdempotentMessageConsumer<T> implements MessageConsumer<T> {

    private static final Logger log = LoggerFactory.getLogger(IdempotentMessageConsumer.class);

    private static final Duration DEFAULT_TTL = Duration.ofDays(1);

    private static final Duration DEFAULT_PROCESSING_TTL = Duration.ofMinutes(5);

    private static final ThreadLocal<Set<String>> OUTER_GUARDED_KEYS = new ThreadLocal<>();

    private final MessageConsumer<T> delegate;

    private final IdempotentRepository repository;

    private final Duration ttl;

    private final Duration processingTtl;

    private final String consumerGroup;

    /**
     * 创建默认 1 天幂等窗口的消息消费者。
     */
    public IdempotentMessageConsumer(MessageConsumer<T> delegate, IdempotentRepository repository) {
        this(delegate, repository, DEFAULT_TTL);
    }

    /**
     * 创建指定幂等窗口的消息消费者。
     */
    public IdempotentMessageConsumer(MessageConsumer<T> delegate, IdempotentRepository repository, Duration ttl) {
        this(delegate, repository, ttl, DEFAULT_PROCESSING_TTL, "");
    }

    /**
     * 创建指定幂等窗口、处理中超时和消费组的消息消费者。
     *
     * @param delegate 业务消费者
     * @param repository 幂等存储
     * @param ttl 完成标记保留时长
     * @param processingTtl 处理中标记保留时长，应大于单条消息最大处理耗时
     * @param consumerGroup 消费组；多个服务共用同一个 Redis 消费同一 topic 时必须区分，否则 A 服务消费后 B 服务会跳过
     */
    public IdempotentMessageConsumer(
            MessageConsumer<T> delegate,
            IdempotentRepository repository,
            Duration ttl,
            Duration processingTtl,
            String consumerGroup) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.ttl = positiveOrDefault(ttl, DEFAULT_TTL);
        this.processingTtl = positiveOrDefault(processingTtl, DEFAULT_PROCESSING_TTL);
        this.consumerGroup = consumerGroup == null ? "" : consumerGroup.trim();
    }

    /**
     * 同一个 consumerGroup + topic + messageId 在幂等窗口内只成功消费一次。
     */
    @Override
    public void consume(MessageEnvelope<T> message) {
        Objects.requireNonNull(message, "message must not be null");
        String baseKey = buildBaseKey(consumerGroup, message.topic(), message.messageId());
        if (isOuterGuarded(baseKey)) {
            delegate.consume(message);
            return;
        }
        String processingKey = baseKey + ":processing";
        String doneKey = baseKey + ":done";
        if (repository.exists(doneKey)) {
            return;
        }
        Optional<String> processingOwner = repository.acquire(processingKey, processingTtl);
        if (processingOwner.isEmpty()) {
            throw new MessageRetryLaterException("message is being processed by another consumer: " + message.messageId());
        }
        try {
            if (repository.exists(doneKey)) {
                return;
            }
            long startedAt = System.nanoTime();
            delegate.consume(message);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);
            if (elapsed.compareTo(processingTtl) > 0) {
                // 处理中标记没有续期：超时后重投的同一条消息可能已被另一个消费者并发处理。
                log.warn("MQ message processing took {} which exceeds processing-ttl {}, the message may have been "
                        + "processed concurrently by another consumer: topic={}, messageId={}. Raise "
                        + "chaos.mq.consumer.processing-ttl or use the transactional inbox "
                        + "(chaos.mq.consumer.inbox.enabled=true)", elapsed, processingTtl, message.topic(),
                        message.messageId());
            }
            try {
                repository.save(doneKey, ttl);
            } catch (RuntimeException ex) {
                // 完成标记与业务数据不在同一个事务里：业务已成功但标记写失败，消息重投后业务会再执行一次。
                log.error("MQ message was handled but its done mark could not be saved, it will be redelivered and "
                        + "handled again: topic={}, messageId={}. Consumers that write to a database should use the "
                        + "transactional inbox (chaos.mq.consumer.inbox.enabled=true)", message.topic(),
                        message.messageId(), ex);
                throw ex;
            }
        } finally {
            // 按持有者令牌释放：处理时间超过 processingTtl 后标记可能已被其他消费者重新获取，不能误删。
            repository.release(processingKey, processingOwner.get());
        }
    }

    /**
     * 生成统一的消息消费幂等基础键，供容器拦截器与消费者包装器共享。
     *
     * @param consumerGroup 消费组
     * @param topic 主题
     * @param messageId 消息唯一 ID
     * @return 幂等基础键
     */
    public static String buildBaseKey(String consumerGroup, String topic, String messageId) {
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("message topic must not be blank");
        }
        if (messageId == null || messageId.isBlank()) {
            throw new IllegalArgumentException("messageId must not be blank for idempotent consumption");
        }
        String normalizedGroup = consumerGroup == null ? "" : consumerGroup.trim();
        String groupPrefix = normalizedGroup.isEmpty() ? "" : normalizedGroup + ":";
        return "mq:" + groupPrefix + topic.trim() + ":" + messageId.trim();
    }

    /**
     * 登记外层容器拦截器已接管当前线程上该消息键的幂等锁，防止内层重复包装时自锁冲突。
     *
     * @param baseKey 幂等基础键
     */
    public static void enterOuterGuard(String baseKey) {
        Set<String> keys = OUTER_GUARDED_KEYS.get();
        if (keys == null) {
            keys = new HashSet<>();
            OUTER_GUARDED_KEYS.set(keys);
        }
        keys.add(baseKey);
    }

    /**
     * 退出外层容器拦截器在当前线程上的幂等保护登记。
     *
     * @param baseKey 幂等基础键
     */
    public static void exitOuterGuard(String baseKey) {
        Set<String> keys = OUTER_GUARDED_KEYS.get();
        if (keys == null) {
            return;
        }
        keys.remove(baseKey);
        if (keys.isEmpty()) {
            OUTER_GUARDED_KEYS.remove();
        }
    }

    private static boolean isOuterGuarded(String baseKey) {
        Set<String> keys = OUTER_GUARDED_KEYS.get();
        return keys != null && keys.contains(baseKey);
    }

    private static Duration positiveOrDefault(Duration value, Duration defaultValue) {
        return value == null || value.isNegative() || value.isZero() ? defaultValue : value;
    }
}
