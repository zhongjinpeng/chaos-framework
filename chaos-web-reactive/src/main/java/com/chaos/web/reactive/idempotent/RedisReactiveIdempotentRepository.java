package com.chaos.web.reactive.idempotent;

import com.chaos.core.idempotent.IdempotentAcquisition;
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
 * <p>载荷指纹：{@link #acquire(String, Duration, String)} 把指纹拼在占位值里（{@code <令牌>|fp=<指纹>}），
 * 用单 key Lua 脚本原子完成"不存在则占位，否则比较指纹"，与 Redis Cluster 兼容；发出的持有者令牌即完整占位值，
 * {@link #release(String, String)} 的比较删除无需改动。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisReactiveIdempotentRepository implements ReactiveIdempotentRepository {

    private static final DefaultRedisScript<Long> COMPARE_AND_DELETE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    /**
     * 占位值中令牌与载荷指纹的分隔段。
     */
    static final String FINGERPRINT_SEPARATOR = "|fp=";

    /**
     * 带指纹占位脚本：占位成功返回 1；已被占用且指纹相同或占用者未记录指纹返回 0；指纹不同返回 -1。
     */
    private static final DefaultRedisScript<Long> ACQUIRE_WITH_FINGERPRINT_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('set', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then return 1 end "
                    + "local v = redis.call('get', KEYS[1]) "
                    + "if not v then return 0 end "
                    + "local i = string.find(v, ARGV[3], 1, true) "
                    + "if not i then return 0 end "
                    + "if string.sub(v, i + string.len(ARGV[3])) == ARGV[4] then return 0 end "
                    + "return -1",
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

    @Override
    public Mono<IdempotentAcquisition> acquire(String key, Duration ttl, String fingerprint) {
        return Mono.defer(() -> {
            String value = UUID.randomUUID() + FINGERPRINT_SEPARATOR + fingerprint;
            return redisTemplate.execute(ACQUIRE_WITH_FINGERPRINT_SCRIPT, List.of(keyPrefix + key),
                            List.of(value, String.valueOf(Math.max(ttl.toMillis(), 1L)), FINGERPRINT_SEPARATOR,
                                    fingerprint))
                    .next()
                    .map(result -> {
                        if (result == 1L) {
                            return IdempotentAcquisition.acquired(value);
                        }
                        return result < 0 ? IdempotentAcquisition.payloadMismatch() : IdempotentAcquisition.duplicate();
                    })
                    .defaultIfEmpty(IdempotentAcquisition.duplicate());
        });
    }

    @Override
    public Mono<Boolean> exists(String key) {
        return redisTemplate.hasKey(keyPrefix + key);
    }

    @Override
    public Mono<Void> save(String key, Duration ttl) {
        return redisTemplate.opsForValue().set(keyPrefix + key, "1", ttl).then();
    }
}
