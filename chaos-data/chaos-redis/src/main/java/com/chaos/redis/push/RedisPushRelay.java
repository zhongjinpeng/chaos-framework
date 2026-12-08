package com.chaos.redis.push;

import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushRelay;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 基于 Redis Pub/Sub 的推送转发：发布到频道，所有实例（包括本实例）收到后投递给各自的在线连接。
 *
 * <p>Pub/Sub 不持久化，实例离线期间的消息不会补发，与 SSE 推送“尽力而为”的语义一致。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisPushRelay implements PushRelay, MessageListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(RedisPushRelay.class);

    private final StringRedisTemplate redisTemplate;

    private final String channel;

    private final ObjectMapper objectMapper;

    private final List<Consumer<PushMessage>> subscribers = new CopyOnWriteArrayList<>();

    /**
     * 创建 Redis 推送转发。注册到 {@code RedisMessageListenerContainer} 并监听同一频道后才能收到消息。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @param channel 频道
     * @param objectMapper JSON 序列化
     */
    public RedisPushRelay(StringRedisTemplate redisTemplate, String channel, ObjectMapper objectMapper) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.channel = Objects.requireNonNull(channel, "channel must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @Override
    public void publish(PushMessage message) {
        try {
            redisTemplate.convertAndSend(channel, objectMapper.writeValueAsString(message));
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("push message cannot be serialized", ex);
        }
    }

    @Override
    public void subscribe(Consumer<PushMessage> subscriber) {
        subscribers.add(subscriber);
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        PushMessage pushMessage;
        try {
            pushMessage = objectMapper.readValue(new String(message.getBody(), StandardCharsets.UTF_8), PushMessage.class);
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            LOGGER.warn("Ignored malformed push message on channel {}", channel, ex);
            return;
        }
        for (Consumer<PushMessage> subscriber : subscribers) {
            try {
                subscriber.accept(pushMessage);
            } catch (RuntimeException ex) {
                LOGGER.warn("Push subscriber failed on channel {}", channel, ex);
            }
        }
    }

    /**
     * 返回频道名。
     *
     * @return 频道
     */
    public String channel() {
        return channel;
    }
}
