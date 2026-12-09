package com.chaos.redis.cache;

import com.chaos.core.metrics.ChaosMetrics;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;

/**
 * 基于 Caffeine（L1）与共享 {@link CacheManager}（L2，通常为 {@code RedisCacheManager}）的两级缓存管理器。
 *
 * <p>默认按当前请求租户隔离非白名单缓存命名空间，并支持空值占位独立短过期时间与跨实例 L1 广播失效。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TwoLevelCacheManager implements CacheManager {

    private static final Duration DEFAULT_NULL_VALUE_TTL = Duration.ofSeconds(30);

    private final CacheManager l2CacheManager;
    private final long l1MaxSize;
    private final Duration l1Ttl;
    private final Duration nullValueTtl;
    private final boolean cacheNullValues;
    private final boolean singleFlight;
    private final boolean tenantIsolationEnabled;
    private final Set<String> globalCacheNames;
    private final String instanceId;
    private final ConcurrentMap<String, TwoLevelCache> caches = new ConcurrentHashMap<>();
    private volatile TwoLevelCacheInvalidator invalidator;
    private final ChaosMetrics metrics;

    /**
     * 创建两级缓存管理器。
     *
     * @param l2CacheManager 共享 L2 缓存管理器
     * @param l1MaxSize 每个 cache 的本地 L1 最大条目数
     * @param l1Ttl 本地 L1 过期时间
     * @param cacheNullValues 是否缓存空值防止穿透
     * @param singleFlight 是否开启按 key 单飞加载防止击穿
     */
    public TwoLevelCacheManager(
            CacheManager l2CacheManager,
            long l1MaxSize,
            Duration l1Ttl,
            boolean cacheNullValues,
            boolean singleFlight) {
        this(l2CacheManager, l1MaxSize, l1Ttl, cacheNullValues, singleFlight,
                UUID.randomUUID().toString(), TwoLevelCacheInvalidator.noop(), null);
    }

    /**
     * 创建支持跨实例 L1 广播失效与命中率指标的两级缓存管理器。
     *
     * @param l2CacheManager 共享 L2 缓存管理器
     * @param l1MaxSize 每个 cache 的本地 L1 最大条目数
     * @param l1Ttl 本地 L1 过期时间
     * @param cacheNullValues 是否缓存空值防止穿透
     * @param singleFlight 是否开启按 key 单飞加载防止击穿
     * @param instanceId 本实例标识
     * @param invalidator 失效广播发布器
     * @param metrics 指标记录器，为 {@code null} 时不记录
     */
    public TwoLevelCacheManager(
            CacheManager l2CacheManager,
            long l1MaxSize,
            Duration l1Ttl,
            boolean cacheNullValues,
            boolean singleFlight,
            String instanceId,
            TwoLevelCacheInvalidator invalidator,
            ChaosMetrics metrics) {
        this(
                l2CacheManager,
                l1MaxSize,
                l1Ttl,
                DEFAULT_NULL_VALUE_TTL,
                cacheNullValues,
                singleFlight,
                true,
                Set.of(),
                instanceId,
                invalidator,
                metrics);
    }

    /**
     * 创建支持独立空值短 TTL、多租户缓存隔离与全局共享缓存白名单的两级缓存管理器。
     *
     * @param l2CacheManager 共享 L2 缓存管理器
     * @param l1MaxSize 每个 cache 的本地 L1 最大条目数
     * @param l1Ttl 本地 L1 正常值过期时间
     * @param nullValueTtl 空值占位短过期时间
     * @param cacheNullValues 是否缓存空值防止穿透
     * @param singleFlight 是否开启按 key 单飞加载防止击穿
     * @param tenantIsolationEnabled 是否开启多租户缓存作用域隔离
     * @param globalCacheNames 跨租户全局共享缓存名称白名单
     * @param instanceId 本实例标识
     * @param invalidator 失效广播发布器
     * @param metrics 指标记录器，为 {@code null} 时不记录
     */
    public TwoLevelCacheManager(
            CacheManager l2CacheManager,
            long l1MaxSize,
            Duration l1Ttl,
            Duration nullValueTtl,
            boolean cacheNullValues,
            boolean singleFlight,
            boolean tenantIsolationEnabled,
            Collection<String> globalCacheNames,
            String instanceId,
            TwoLevelCacheInvalidator invalidator,
            ChaosMetrics metrics) {
        this.l2CacheManager = Objects.requireNonNull(l2CacheManager, "l2CacheManager must not be null");
        this.l1MaxSize = l1MaxSize;
        this.l1Ttl = l1Ttl;
        this.nullValueTtl = (nullValueTtl == null || nullValueTtl.isNegative() || nullValueTtl.isZero())
                ? DEFAULT_NULL_VALUE_TTL
                : nullValueTtl;
        this.cacheNullValues = cacheNullValues;
        this.singleFlight = singleFlight;
        this.tenantIsolationEnabled = tenantIsolationEnabled;
        this.globalCacheNames = normalizeCacheNames(globalCacheNames);
        this.instanceId = instanceId == null || instanceId.isBlank() ? UUID.randomUUID().toString() : instanceId;
        this.invalidator = invalidator == null ? TwoLevelCacheInvalidator.noop() : invalidator;
        this.metrics = metrics;
    }

    /**
     * 返回当前实例的唯一标识，用于识别广播消息是否来自本机。
     */
    public String getInstanceId() {
        return instanceId;
    }

    /**
     * 绑定或替换跨实例失效广播发布器。
     */
    public void setInvalidator(TwoLevelCacheInvalidator invalidator) {
        this.invalidator = invalidator == null ? TwoLevelCacheInvalidator.noop() : invalidator;
    }

    /**
     * 处理来自其他实例的 L1 失效广播消息；本实例发出的消息会被自动忽略。
     */
    public void handleInvalidation(TwoLevelCacheInvalidationMessage message) {
        if (message == null || instanceId.equals(message.originId())) {
            return;
        }
        TwoLevelCache local = caches.get(message.cacheName());
        if (local == null) {
            return;
        }
        if (message.action() == TwoLevelCacheInvalidationMessage.Action.CLEAR) {
            local.clearLocal();
        } else {
            local.evictLocal(message.key());
        }
    }

    /**
     * 清空本实例全部两级缓存的本地 L1（不操作 L2、不广播），用于失效广播可能丢失后的自愈：
     * 广播发布失败、或 Pub/Sub 订阅（重新）建立时调用。
     */
    public void clearLocalCaches() {
        caches.values().forEach(TwoLevelCache::clearLocal);
    }

    @Override
    public Cache getCache(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String trimmedName = name.trim();
        TwoLevelCache existing = caches.get(trimmedName);
        if (existing != null) {
            return existing;
        }
        Cache l2Cache = l2CacheManager.getCache(trimmedName);
        if (l2Cache == null) {
            return null;
        }
        boolean tenantIsolated = tenantIsolationEnabled && !globalCacheNames.contains(trimmedName);
        return caches.computeIfAbsent(
                trimmedName,
                cacheName -> new TwoLevelCache(
                        cacheName,
                        l2Cache,
                        l1MaxSize,
                        l1Ttl,
                        nullValueTtl,
                        cacheNullValues,
                        singleFlight,
                        tenantIsolated,
                        instanceId,
                        () -> invalidator,
                        metrics));
    }

    @Override
    public Collection<String> getCacheNames() {
        return l2CacheManager.getCacheNames();
    }

    private static Set<String> normalizeCacheNames(Collection<String> names) {
        if (names == null || names.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String name : names) {
            if (name != null && !name.isBlank()) {
                normalized.add(name.trim());
            }
        }
        return normalized.isEmpty() ? Set.of() : Set.copyOf(normalized);
    }
}
