package com.chaos.security.redis.authorization;

import com.chaos.core.ratelimit.RateLimitContext;
import com.chaos.core.ratelimit.RateLimiter;
import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * 基于 {@link StringRedisTemplate} 的集群滑动窗口限流器，供授权服务器认证端点配额使用。
 *
 * <p>授权服务器场景只依赖 spring-data-redis（没有 Redisson），容器里没有其他 {@link RateLimiter} Bean 时由
 * 自动装配用它为短信发码、登录与图形验证码配额提供多实例共享计数。算法与 chaos-redis 的
 * {@code RedissonRateLimiter} 一致：一个 Lua 脚本内按"上一窗口剩余比例加权 + 当前窗口计数"估算，未超限才自增；
 * 时间取自 Redis 服务端 {@code TIME}，计数 key 带 hash tag 以兼容 Redis Cluster。统计窗口取
 * {@link RateLimitContext#window()}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisAuthorizationRateLimiter implements RateLimiter {

    /**
     * 默认 Redis key 前缀。
     */
    public static final String DEFAULT_KEY_PREFIX = "chaos:authorization:rate-limit";

    static final String SLIDING_WINDOW_SCRIPT = """
            local window = tonumber(ARGV[1])
            local limit = tonumber(ARGV[2])
            local time = redis.call('TIME')
            local nowMs = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
            local current = math.floor(nowMs / window)
            local currentKey = KEYS[1] .. ':' .. current
            local previousKey = KEYS[1] .. ':' .. (current - 1)
            local previousCount = tonumber(redis.call('GET', previousKey) or '0')
            local currentCount = tonumber(redis.call('GET', currentKey) or '0')
            local elapsedRatio = (nowMs % window) / window
            if previousCount * (1 - elapsedRatio) + currentCount >= limit then
                return 0
            end
            currentCount = redis.call('INCR', currentKey)
            if currentCount == 1 then
                redis.call('PEXPIRE', currentKey, window * 2)
            end
            return 1
            """;

    private static final RedisScript<Long> SCRIPT = new DefaultRedisScript<>(SLIDING_WINDOW_SCRIPT, Long.class);

    private final StringRedisTemplate redisTemplate;

    private final String keyPrefix;

    /**
     * 创建 Redis 限流器。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @param keyPrefix key 前缀，为空时使用 {@link #DEFAULT_KEY_PREFIX}
     */
    public RedisAuthorizationRateLimiter(StringRedisTemplate redisTemplate, String keyPrefix) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.keyPrefix = RedisKeyPrefixes.normalize(keyPrefix, DEFAULT_KEY_PREFIX);
    }

    @Override
    public boolean tryAcquire(RateLimitContext context) {
        Objects.requireNonNull(context, "context must not be null");
        if (context.permits() <= 0) {
            return false;
        }
        String rawKey = context.key();
        if (rawKey == null || rawKey.isBlank()) {
            throw new IllegalArgumentException("rate limit key must not be blank");
        }
        long windowMillis = Math.max(1L, context.window().toMillis());
        String safeHashTag = rawKey.trim().replace('{', '_').replace('}', '_');
        String baseKey = keyPrefix + ":{" + safeHashTag + "}:w" + windowMillis;
        Long allowed = redisTemplate.execute(
                SCRIPT,
                List.of(baseKey),
                String.valueOf(windowMillis),
                String.valueOf(context.permits()));
        return allowed != null && allowed == 1L;
    }

    /**
     * 返回规范化后的 key 前缀。
     */
    public String keyPrefix() {
        return keyPrefix;
    }
}
