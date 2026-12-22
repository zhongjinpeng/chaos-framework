package com.chaos.security.redis.authorization;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.RedisTemplate;

/**
 * 成员带过期时间的 Redis 索引：ZSET 分值为成员的过期时间（epoch 毫秒），写入与读取都会清掉已过期成员，
 * 长期活跃的用户、租户不断续期时索引也不会无限增长。
 *
 * <p>调用方传入旧版 SET 索引的键名，ZSET 使用派生键，因此两种结构永不同名。旧 SET 不再写入，
 * 只供读取合并与删除，最迟在原 TTL 到期后由 Redis 自动删除。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
final class ExpiringRedisIndex {

    private final RedisTemplate<Object, Object> redisTemplate;

    private final String prefix;

    private final Clock clock;

    ExpiringRedisIndex(RedisTemplate<Object, Object> redisTemplate, String prefix, Clock clock) {
        this.redisTemplate = redisTemplate;
        this.prefix = prefix;
        this.clock = clock;
    }

    void add(String indexKey, String member, Duration ttl) {
        Instant now = clock.instant();
        String zsetKey = zsetKey(indexKey);
        pruneExpired(zsetKey, now);
        redisTemplate.opsForZSet().add(zsetKey, member, now.plus(ttl).toEpochMilli());
        extendExpire(zsetKey, ttl);
    }

    void remove(String indexKey, String member) {
        redisTemplate.opsForZSet().remove(zsetKey(indexKey), member);
        removeLegacy(indexKey, member);
    }

    void removeLegacy(String indexKey, String member) {
        redisTemplate.opsForSet().remove(indexKey, member);
    }

    /**
     * 读取未过期成员，最多 {@code maxResults} 个；传 {@link Integer#MAX_VALUE} 表示全部。
     */
    Set<String> members(String indexKey, int maxResults) {
        Instant now = clock.instant();
        String zsetKey = zsetKey(indexKey);
        pruneExpired(zsetKey, now);
        return toStrings(maxResults == Integer.MAX_VALUE
                ? redisTemplate.opsForZSet().rangeByScore(zsetKey, now.toEpochMilli(), Double.POSITIVE_INFINITY)
                : redisTemplate.opsForZSet().rangeByScore(
                        zsetKey, now.toEpochMilli(), Double.POSITIVE_INFINITY, 0, maxResults));
    }

    /**
     * 读取旧版 SET 中的成员；其中没有过期信息，调用方需自行确认成员是否仍有效。
     */
    Set<String> legacyMembers(String indexKey) {
        return toStrings(redisTemplate.opsForSet().members(indexKey));
    }

    /**
     * {@code <prefix>:principal:...} 对应 {@code <prefix>:zidx:principal:...}；同名不同类型会触发 WRONGTYPE。
     */
    private String zsetKey(String indexKey) {
        return prefix + ":zidx" + indexKey.substring(prefix.length());
    }

    private void pruneExpired(String zsetKey, Instant now) {
        redisTemplate.opsForZSet().removeRangeByScore(zsetKey, Double.NEGATIVE_INFINITY, now.toEpochMilli());
    }

    /**
     * 单调延长共享索引的过期时间，防止短生命期会话覆盖并缩短同用户/同租户长生命期会话的索引 TTL。
     */
    private void extendExpire(String key, Duration ttl) {
        long targetSeconds = Math.max(1L, ttl.toSeconds());
        try {
            Long currentSeconds = redisTemplate.getExpire(key, TimeUnit.SECONDS);
            if (currentSeconds != null && currentSeconds >= targetSeconds) {
                return;
            }
        } catch (RuntimeException ignored) {
            // 测试替身未实现 getExpire 时退化为直接设置 TTL
        }
        redisTemplate.expire(key, ttl);
    }

    private static Set<String> toStrings(Set<Object> values) {
        Set<String> result = new LinkedHashSet<>();
        if (values != null) {
            values.stream().filter(Objects::nonNull).map(Object::toString).forEach(result::add);
        }
        return result;
    }
}
