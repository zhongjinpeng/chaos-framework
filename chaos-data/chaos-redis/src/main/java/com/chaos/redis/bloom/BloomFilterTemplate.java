package com.chaos.redis.bloom;

import com.chaos.redis.key.RedisKeyPrefix;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 布隆过滤器模板。
 *
 * <p>必须先调用 {@link #create} 初始化容量和误判率。未初始化时调用 {@link #add} 会给出明确提示。</p>
 *
 * <p>{@link #mightContain} 采用 fail-open 语义：过滤器不存在（冷启动未预热、Redis 被 flush 或 key 被淘汰）
 * 时返回 {@code true}，交由下游（缓存 / 数据库）做最终判断，避免把所有合法 id 误判为“不存在”；
 * 同时按过滤器名限频输出 WARN 日志提醒重建。需要区分“未初始化”的调用方可使用 {@link #isInitialized}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class BloomFilterTemplate {

    private static final Logger log = LoggerFactory.getLogger(BloomFilterTemplate.class);

    /** 同一过滤器缺失告警的最小间隔（毫秒）。 */
    private static final long MISSING_WARN_INTERVAL_MILLIS = 60_000L;

    private final RedissonClient redissonClient;

    private final RedisKeyPrefix keyPrefix;

    private final Map<String, RBloomFilter<?>> filters = new ConcurrentHashMap<>();

    private final Map<String, Long> lastMissingWarn = new ConcurrentHashMap<>();

    /**
     * 创建不带 key 前缀的布隆过滤器模板。
     */
    public BloomFilterTemplate(RedissonClient redissonClient) {
        this(redissonClient, RedisKeyPrefix.none());
    }

    /**
     * 创建带 key 前缀的布隆过滤器模板。
     */
    public BloomFilterTemplate(RedissonClient redissonClient, RedisKeyPrefix keyPrefix) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.keyPrefix = keyPrefix == null ? RedisKeyPrefix.none() : keyPrefix;
    }

    /**
     * 创建或获取布隆过滤器；已存在时保留原有容量配置。
     */
    @SuppressWarnings("unchecked")
    public <T> RBloomFilter<T> create(String name, long expectedInsertions, double falseProbability) {
        return (RBloomFilter<T>) filters.computeIfAbsent(name, key -> {
            RBloomFilter<T> filter = redissonClient.getBloomFilter(keyPrefix.apply(key));
            filter.tryInit(expectedInsertions, falseProbability);
            return filter;
        });
    }

    /**
     * 判断元素是否可能存在。
     *
     * <p>过滤器不存在或已被删除时 fail-open 返回 {@code true}，并限频输出 WARN 日志。</p>
     */
    public <T> boolean mightContain(String name, T value) {
        RBloomFilter<T> filter = existing(name);
        if (filter == null) {
            warnMissing(name);
            return true;
        }
        try {
            return filter.contains(value);
        } catch (IllegalStateException ex) {
            // 本地缓存了过滤器句柄，但 Redis 中的过滤器已被 flush / 淘汰（Redisson 报未初始化或配置变化）。
            if (filter.isExists()) {
                throw ex;
            }
            filters.remove(name, filter);
            warnMissing(name);
            return true;
        }
    }

    /**
     * 判断过滤器是否已在 Redis 中初始化。
     */
    public boolean isInitialized(String name) {
        return existing(name) != null;
    }

    /**
     * 添加元素。
     *
     * @throws IllegalStateException 过滤器尚未通过 {@link #create} 初始化
     */
    public <T> boolean add(String name, T value) {
        RBloomFilter<T> filter = existing(name);
        if (filter == null) {
            throw new IllegalStateException("Bloom filter is not initialized, call create(...) first: " + name);
        }
        return filter.add(value);
    }

    @SuppressWarnings("unchecked")
    private <T> RBloomFilter<T> existing(String name) {
        RBloomFilter<?> cached = filters.get(name);
        if (cached != null) {
            return (RBloomFilter<T>) cached;
        }
        // 其他实例可能已经初始化过同名过滤器，此时直接复用。
        RBloomFilter<T> filter = redissonClient.getBloomFilter(keyPrefix.apply(name));
        if (!filter.isExists()) {
            return null;
        }
        filters.putIfAbsent(name, filter);
        return filter;
    }

    private void warnMissing(String name) {
        long now = System.currentTimeMillis();
        Long previous = lastMissingWarn.get(name);
        if (previous != null && now - previous < MISSING_WARN_INTERVAL_MILLIS) {
            return;
        }
        boolean claimed = previous == null
                ? lastMissingWarn.putIfAbsent(name, now) == null
                : lastMissingWarn.replace(name, previous, now);
        if (claimed) {
            log.warn("Bloom filter '{}' does not exist in Redis (not created, flushed or evicted); "
                    + "mightContain fails open and returns true until it is rebuilt via create(...)", name);
        }
    }
}
