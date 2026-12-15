package com.chaos.redis.cache;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.SubscriptionListener;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 基于 Redis Pub/Sub 的两级缓存 L1 跨实例失效同步桥接器。
 *
 * <p>写/淘汰/清空事件通过 {@link StringRedisTemplate#convertAndSend(String, Object)} 广播到指定 topic；
 * 订阅端收到消息并解码后交由本地回调执行本节点 L1 淘汰。</p>
 *
 * <p>Redis Pub/Sub 不保证送达：发布失败、或订阅连接断开期间的消息都会丢失。为避免本地 L1 长期保留陈旧数据，
 * 桥接器在发布失败时、以及每次（重新）订阅成功时（实现 {@link SubscriptionListener}，由
 * {@code RedisMessageListenerContainer} 回调）执行 {@code localResync}，通常是清空本实例全部 L1，退回到读取 L2。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisTwoLevelCacheInvalidationBridge
        implements TwoLevelCacheInvalidator, MessageListener, SubscriptionListener {

    private static final Logger log = LoggerFactory.getLogger(RedisTwoLevelCacheInvalidationBridge.class);

    private final StringRedisTemplate redisTemplate;
    private final String topic;
    private final Consumer<TwoLevelCacheInvalidationMessage> localConsumer;
    private final Runnable localResync;

    /**
     * 创建 Redis Pub/Sub 失效同步桥接器。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @param topic 广播通道名称
     * @param localConsumer 本地 L1 失效消费逻辑
     */
    public RedisTwoLevelCacheInvalidationBridge(
            StringRedisTemplate redisTemplate,
            String topic,
            Consumer<TwoLevelCacheInvalidationMessage> localConsumer) {
        this(redisTemplate, topic, localConsumer, () -> {
        });
    }

    /**
     * 创建带本地 L1 自愈回调的 Redis Pub/Sub 失效同步桥接器。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @param topic 广播通道名称
     * @param localConsumer 本地 L1 失效消费逻辑
     * @param localResync 失效广播可能丢失时执行的本地自愈逻辑（通常为清空本实例全部 L1）
     */
    public RedisTwoLevelCacheInvalidationBridge(
            StringRedisTemplate redisTemplate,
            String topic,
            Consumer<TwoLevelCacheInvalidationMessage> localConsumer,
            Runnable localResync) {
        this.localResync = Objects.requireNonNull(localResync, "localResync must not be null");
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("topic must not be blank");
        }
        this.topic = topic;
        this.localConsumer = Objects.requireNonNull(localConsumer, "localConsumer must not be null");
    }

    /**
     * 返回广播使用的 Redis Pub/Sub 通道名。
     */
    public String getTopic() {
        return topic;
    }

    @Override
    public void publish(TwoLevelCacheInvalidationMessage message) {
        if (message == null) {
            return;
        }
        try {
            redisTemplate.convertAndSend(topic, message.encode());
        } catch (RuntimeException ex) {
            log.warn("Failed to broadcast L1 cache invalidation on topic={}, cache={}; clearing local L1: {}",
                    topic, message.cacheName(), ex.getMessage());
            // 发布失败通常意味着本实例与 Redis 的连接异常，订阅端同样可能漏收其他实例的失效消息。
            resyncLocal("publish failure");
        }
    }

    /**
     * 订阅（含断线重连后的重新订阅）成功时清空本地 L1：断线期间丢失的失效消息无法补发。
     */
    @Override
    public void onChannelSubscribed(byte[] channel, long count) {
        if (channel == null || topic.equals(new String(channel, StandardCharsets.UTF_8))) {
            resyncLocal("channel (re)subscribed");
        }
    }

    private void resyncLocal(String reason) {
        try {
            localResync.run();
        } catch (RuntimeException ex) {
            log.warn("Failed to resync local L1 caches after {} on topic={}: {}", reason, topic, ex.getMessage());
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        if (message == null || message.getBody() == null) {
            return;
        }
        String payload = new String(message.getBody(), StandardCharsets.UTF_8);
        Optional<TwoLevelCacheInvalidationMessage> decoded = TwoLevelCacheInvalidationMessage.decode(payload);
        if (decoded.isEmpty()) {
            log.debug("Ignored malformed two-level cache invalidation payload on topic={}", topic);
            return;
        }
        try {
            localConsumer.accept(decoded.get());
        } catch (RuntimeException ex) {
            log.warn("Failed to apply L1 cache invalidation for cache={}: {}",
                    decoded.get().cacheName(), ex.getMessage());
        }
    }
}
