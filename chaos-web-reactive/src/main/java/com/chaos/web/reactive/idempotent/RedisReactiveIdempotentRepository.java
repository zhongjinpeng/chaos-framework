package com.chaos.web.reactive.idempotent;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import reactor.core.publisher.Mono;

/**
 * 基于 {@link ReactiveStringRedisTemplate} 的分布式非阻塞响应式幂等仓储实现。
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisReactiveIdempotentRepository implements ReactiveIdempotentRepository {

    private static final DefaultRedisScript<Long> COMPARE_AND_DELETE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final ReactiveStringRedisTemplate redisTemplate;
    private final String keyPrefix;

    /**
     * 创建 Redis 响应式幂等仓储。
     */
    public RedisReactiveIdempotentRepository(ReactiveStringRedisTemplate redisTemplate, String keyPrefix) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.keyPrefix = keyPrefix == null ? "chaos:web-reactive:idempotent:" : keyPrefix;
    }

    @Override
    public Mono<Boolean> saveIfAbsent(String key, Duration ttl) {
        return acquire(key, ttl).hasElement();
    }

    @Override
    public Mono<Void> remove(String key) {
        return redisTemplate.delete(keyPrefix + key).then();
    }

    @Override
    public Mono<String> acquire(String key, Duration ttl) {
        return Mono.defer(() -> {
            String ownerToken = UUID.randomUUID().toString();
            return redisTemplate.opsForValue()
                    .setIfAbsent(keyPrefix + key, ownerToken, ttl)
                    .filter(Boolean.TRUE::equals)
                    .map(saved -> ownerToken);
        });
    }

    @Override
    public Mono<Void> release(String key, String ownerToken) {
        if (ownerToken == null || ownerToken.isBlank()) {
            return remove(key);
        }
        return redisTemplate.execute(COMPARE_AND_DELETE_SCRIPT, List.of(keyPrefix + key), List.of(ownerToken))
                .then();
    }
}
