package com.chaos.redis.number;

import com.chaos.core.number.SequenceStore;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * 基于 Redis 原子 Lua 脚本（{@code INCR + PEXPIRE}）的分布式业务单号计数器。
 *
 * <p>计数自增与过期时间设置合并在单条原子 Lua 脚本内完成，并在发现历史遗留永不过期 key（{@code PTTL == -1}）时自动补设过期，
 * 彻底消除先 {@code INCR} 再 {@code EXPIRE} 之间进程崩溃导致 key 永久泄漏的隐患。Redis 必须开启持久化（AOF），
 * 否则 Redis 重启后计数从 1 开始会产生重复单号；对重复零容忍的单号可改用 JDBC 号段或在业务表上加唯一约束兜底。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisSequenceStore implements SequenceStore {

    static final RedisScript<Long> INCREMENT_AND_EXPIRE_SCRIPT = new DefaultRedisScript<>(
            "local current = redis.call('INCR', KEYS[1])\n"
                    + "local ttlMs = tonumber(ARGV[1])\n"
                    + "if ttlMs ~= nil and ttlMs > 0 then\n"
                    + "    if current == 1 or redis.call('PTTL', KEYS[1]) == -1 then\n"
                    + "        redis.call('PEXPIRE', KEYS[1], ttlMs)\n"
                    + "    end\n"
                    + "end\n"
                    + "return current",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    private final String keyPrefix;

    /**
     * 创建计数器。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @param keyPrefix key 前缀，通常为应用的 {@code chaos.redis.key-prefix}
     */
    public RedisSequenceStore(StringRedisTemplate redisTemplate, String keyPrefix) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.keyPrefix = keyPrefix == null ? "" : keyPrefix;
    }

    @Override
    public long next(String key, Duration ttl) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("sequence key must not be blank");
        }
        String redisKey = keyPrefix + key;
        long ttlMillis = (ttl == null || ttl.isZero() || ttl.isNegative()) ? 0L : Math.max(1L, ttl.toMillis());
        Long value = redisTemplate.execute(INCREMENT_AND_EXPIRE_SCRIPT, List.of(redisKey), Long.toString(ttlMillis));
        if (value == null && redisTemplate.getConnectionFactory() == null) {
            ValueOperations<String, String> valueOps = redisTemplate.opsForValue();
            if (valueOps != null) {
                value = valueOps.increment(redisKey);
                if (value != null && value == 1L && ttlMillis > 0L) {
                    redisTemplate.expire(redisKey, ttl);
                }
            }
        }
        if (value == null) {
            throw new IllegalStateException("Redis INCR script returned null for " + redisKey);
        }
        return value;
    }
}
