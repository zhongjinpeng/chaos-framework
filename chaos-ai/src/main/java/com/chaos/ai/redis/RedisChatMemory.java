package com.chaos.ai.redis;

import com.chaos.ai.ChatMessage;
import com.chaos.ai.memory.ChatMemory;
import com.chaos.ai.memory.ChatMessageJson;
import org.redisson.api.RBucket;
import org.redisson.api.RList;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * 基于 Redis 列表的对话历史，每条消息一个 JSON 元素，只保留最近 {@code maxMessages} 条。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class RedisChatMemory implements ChatMemory {

    private final RedissonClient redissonClient;
    private final int maxMessages;
    private final Duration ttl;

    public RedisChatMemory(RedissonClient redissonClient, int maxMessages, Duration ttl) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient");
        if (maxMessages <= 0) {
            throw new IllegalArgumentException("maxMessages must be positive");
        }
        this.maxMessages = maxMessages;
        this.ttl = Objects.requireNonNull(ttl, "ttl");
    }

    @Override
    public List<ChatMessage> load(String key) {
        return list(key).readAll().stream().map(ChatMessageJson::decode).toList();
    }

    @Override
    public void append(String key, List<ChatMessage> messages) {
        if (messages.isEmpty()) {
            return;
        }
        RList<String> list = list(key);
        list.addAll(messages.stream().map(ChatMessageJson::encode).toList());
        list.trim(-maxMessages, -1);
        list.expire(ttl);
    }

    @Override
    public void clear(String key) {
        list(key).delete();
    }

    @Override
    public boolean claimToolCall(String key, String toolCallId) {
        return claim(key, toolCallId).setIfAbsent("1", ttl);
    }

    @Override
    public void releaseToolCall(String key, String toolCallId) {
        claim(key, toolCallId).delete();
    }

    private RBucket<String> claim(String key, String toolCallId) {
        return redissonClient.getBucket(key + ":claim:" + toolCallId, StringCodec.INSTANCE);
    }

    private RList<String> list(String key) {
        return redissonClient.getList(key, StringCodec.INSTANCE);
    }
}
