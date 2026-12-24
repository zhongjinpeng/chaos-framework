package com.chaos.web.reactive.ratelimit;

import java.time.Duration;
import com.chaos.core.ratelimit.RateLimitContext;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import reactor.core.publisher.Mono;

/**
 * 基于 {@link ReactiveStringRedisTemplate} 与 Lua 脚本的集群非阻塞响应式限流实现。
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisReactiveRateLimiter implements ReactiveRateLimiter {

    private static final DefaultRedisScript<Long> FIXED_WINDOW_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then
                redis.call('EXPIRE', KEYS[1], 2)
            end
            return current
            """,
            Long.class);

    private static final DefaultRedisScript<Long> WINDOW_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then
                redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return current
            """,
            Long.class);

    private final ReactiveStringRedisTemplate redisTemplate;
    private final String keyPrefix;

    /**
     * 创建 Redis 响应式限流器。
     */
    public RedisReactiveRateLimiter(ReactiveStringRedisTemplate redisTemplate, String keyPrefix) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.keyPrefix = keyPrefix == null ? "chaos:web-reactive:rate-limit:" : keyPrefix;
    }

    @Override
    public Mono<Boolean> tryAcquire(String key, int permitsPerSecond) {
        if (permitsPerSecond < 1) {
            return Mono.just(false);
        }
        long epochSecond = Instant.now().getEpochSecond();
        String redisKey = keyPrefix + key + ":" + epochSecond;
        return redisTemplate.execute(FIXED_WINDOW_SCRIPT, List.of(redisKey))
                .next()
                .map(count -> count <= permitsPerSecond)
                .defaultIfEmpty(true);
    }

    /**
     * 按指定窗口做固定窗口计数。默认 1 秒窗口沿用原有 key 与脚本，非默认窗口的 key 追加窗口毫秒数，互不干扰。
     */
    @Override
    public Mono<Boolean> tryAcquire(String key, int permits, Duration window) {
        if (window == null || RateLimitContext.DEFAULT_WINDOW.equals(window)
                || window.isZero() || window.isNegative()) {
            return tryAcquire(key, permits);
        }
        if (permits < 1) {
            return Mono.just(false);
        }
        long windowMillis = Math.max(1L, window.toMillis());
        String redisKey = keyPrefix + key + ":w" + windowMillis + ":" + (System.currentTimeMillis() / windowMillis);
        return redisTemplate.execute(WINDOW_SCRIPT, List.of(redisKey), List.of(String.valueOf(windowMillis * 2)))
                .next()
                .map(count -> count <= permits)
                .defaultIfEmpty(true);
    }
}
