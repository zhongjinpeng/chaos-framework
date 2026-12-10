package com.chaos.ai.redis;

import com.chaos.ai.support.TokenUsageStore;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RedissonClient;

import java.time.Duration;
import java.util.Objects;

/**
 * 基于 Redisson 原子计数的 token 用量存储，多实例共享配额。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class RedisTokenUsageStore implements TokenUsageStore {

    private final RedissonClient redissonClient;

    public RedisTokenUsageStore(RedissonClient redissonClient) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient");
    }

    @Override
    public long get(String key) {
        return redissonClient.getAtomicLong(key).get();
    }

    @Override
    public long add(String key, long tokens, Duration ttl) {
        RAtomicLong counter = redissonClient.getAtomicLong(key);
        long value = counter.addAndGet(tokens);
        counter.expireIfNotSet(ttl);
        return value;
    }
}
