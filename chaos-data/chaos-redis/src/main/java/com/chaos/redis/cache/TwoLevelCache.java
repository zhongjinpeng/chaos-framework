package com.chaos.redis.cache;

import com.chaos.core.context.RequestContext;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.Ticker;
import java.io.Serial;
import java.io.Serializable;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.springframework.cache.Cache;
import org.springframework.cache.support.SimpleValueWrapper;

/**
 * Caffeine（L1）+ Redis（L2）两级缓存实现。
 *
 * <p>读路径优先命中本地 L1，未命中时回源 L2 并回填 L1；写、失效与清空会同步作用于 L2 与 L1。
 * 开启 {@code cacheNullValues} 时使用空值哨兵与独立短 {@code nullValueTtl} 防止缓存穿透；开启 {@code singleFlight}
 * 时按租户作用域 key 分段加锁保证热点 key 失效瞬间只有一个线程回源加载。</p>
 *
 * <p>开启租户隔离（{@code tenantIsolated=true}）时，L1、L2 与跨实例失效广播均自动在当前租户上下文下附加
 * {@code t:<tenantId>:} 作用域前缀，杜绝跨租户缓存串读与串淘汰；检测到活跃的 Spring 事务时，L2 变更与跨节点广播
 * 延迟至 {@code afterCommit} 执行并在回滚时自动清理本地未提交脏缓存。</p>
 *
 * <p>每次读取记录指标 {@code chaos.cache.gets}，标签 {@code cache}（缓存名）与 {@code outcome}
 * （{@code l1_hit} / {@code l2_hit} / {@code miss}），用于计算命中率。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TwoLevelCache implements Cache {

    private static final Object NULL_KEY_SENTINEL = new Object();

    private static final Duration DEFAULT_L1_TTL = Duration.ofMinutes(5);

    private static final Duration DEFAULT_NULL_VALUE_TTL = Duration.ofSeconds(30);

    private static final long SINGLE_FLIGHT_WAIT_SECONDS = 30L;

    private final String name;
    private final com.github.benmanes.caffeine.cache.Cache<Object, Object> l1Cache;
    private final Cache l2Cache;
    private final boolean cacheNullValues;
    private final boolean singleFlight;
    private final boolean tenantIsolated;
    private final String originId;
    private final Supplier<TwoLevelCacheInvalidator> invalidatorSupplier;
    private final ConcurrentHashMap<Object, InFlightLoad> inFlightLoads = new ConcurrentHashMap<>();
    private final ChaosMetrics metrics;

    /**
     * 创建两级缓存。
     *
     * @param name 缓存名称
     * @param l2Cache L2 共享缓存（例如 {@code RedisCache}）
     * @param l1MaxSize 本地 L1 最大条目数
     * @param l1Ttl 本地 L1 写入过期时间
     * @param cacheNullValues 是否缓存空值以防止穿透
     * @param singleFlight 是否开启按 key 分段的单飞加载防止击穿
     */
    public TwoLevelCache(
            String name,
            Cache l2Cache,
            long l1MaxSize,
            Duration l1Ttl,
            boolean cacheNullValues,
            boolean singleFlight) {
        this(name, l2Cache, l1MaxSize, l1Ttl, cacheNullValues, singleFlight,
                UUID.randomUUID().toString(), TwoLevelCacheInvalidator::noop, null);
    }

    /**
     * 创建支持跨实例 L1 广播失效与命中率指标的两级缓存。
     *
     * @param name 缓存名称
     * @param l2Cache L2 共享缓存
     * @param l1MaxSize 本地 L1 最大条目数
     * @param l1Ttl 本地 L1 写入过期时间
     * @param cacheNullValues 是否缓存空值以防止穿透
     * @param singleFlight 是否开启单飞加载
     * @param originId 本实例标识，用于忽略自己发出的失效广播
     * @param invalidatorSupplier 失效广播发布器
     * @param metrics 指标记录器，为 {@code null} 时不记录
     */
    public TwoLevelCache(
            String name,
            Cache l2Cache,
            long l1MaxSize,
            Duration l1Ttl,
            boolean cacheNullValues,
            boolean singleFlight,
            String originId,
            Supplier<TwoLevelCacheInvalidator> invalidatorSupplier,
            ChaosMetrics metrics) {
        this(name, l2Cache, l1MaxSize, l1Ttl, DEFAULT_NULL_VALUE_TTL, cacheNullValues, singleFlight,
                true, originId, invalidatorSupplier, metrics, Ticker.systemTicker());
    }

    /**
     * 创建支持独立空值短 TTL 与多租户作用域隔离的两级缓存。
     *
     * @param name 缓存名称
     * @param l2Cache L2 共享缓存
     * @param l1MaxSize 本地 L1 最大条目数
     * @param l1Ttl 本地 L1 正常值写入过期时间
     * @param nullValueTtl 空值占位短过期时间
     * @param cacheNullValues 是否缓存空值以防止穿透
     * @param singleFlight 是否开启单飞加载
     * @param tenantIsolated 是否按当前租户上下文隔离缓存 key
     * @param originId 本实例标识
     * @param invalidatorSupplier 失效广播发布器
     * @param metrics 指标记录器
     */
    public TwoLevelCache(
            String name,
            Cache l2Cache,
            long l1MaxSize,
            Duration l1Ttl,
            Duration nullValueTtl,
            boolean cacheNullValues,
            boolean singleFlight,
            boolean tenantIsolated,
            String originId,
            Supplier<TwoLevelCacheInvalidator> invalidatorSupplier,
            ChaosMetrics metrics) {
        this(name, l2Cache, l1MaxSize, l1Ttl, nullValueTtl, cacheNullValues, singleFlight,
                tenantIsolated, originId, invalidatorSupplier, metrics, Ticker.systemTicker());
    }

    TwoLevelCache(
            String name,
            Cache l2Cache,
            long l1MaxSize,
            Duration l1Ttl,
            Duration nullValueTtl,
            boolean cacheNullValues,
            boolean singleFlight,
            boolean tenantIsolated,
            String originId,
            Supplier<TwoLevelCacheInvalidator> invalidatorSupplier,
            ChaosMetrics metrics,
            Ticker ticker) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("cache name must not be blank");
        }
        if (originId == null || originId.isBlank()) {
            throw new IllegalArgumentException("originId must not be blank");
        }
        this.name = name;
        this.l2Cache = Objects.requireNonNull(l2Cache, "l2Cache must not be null");
        long maxSize = Math.max(l1MaxSize, 1);
        Duration normalTtl = normalizeDuration(l1Ttl, DEFAULT_L1_TTL);
        Duration effectiveNullTtl = normalizeDuration(nullValueTtl, DEFAULT_NULL_VALUE_TTL);
        long normalNanos = normalTtl.toNanos();
        long nullNanos = Math.min(normalNanos, effectiveNullTtl.toNanos());
        this.l1Cache = Caffeine.newBuilder()
                .maximumSize(maxSize)
                .ticker(ticker == null ? Ticker.systemTicker() : ticker)
                .expireAfter(new Expiry<Object, Object>() {
                    @Override
                    public long expireAfterCreate(Object key, Object value, long currentTime) {
                        return value == NullValue.INSTANCE ? nullNanos : normalNanos;
                    }

                    @Override
                    public long expireAfterUpdate(Object key, Object value, long currentTime, long currentDuration) {
                        return value == NullValue.INSTANCE ? nullNanos : normalNanos;
                    }

                    @Override
                    public long expireAfterRead(Object key, Object value, long currentTime, long currentDuration) {
                        return currentDuration;
                    }
                })
                .build();
        this.cacheNullValues = cacheNullValues;
        this.singleFlight = singleFlight;
        this.tenantIsolated = tenantIsolated;
        this.originId = originId;
        this.invalidatorSupplier = invalidatorSupplier == null ? TwoLevelCacheInvalidator::noop : invalidatorSupplier;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    private static Duration normalizeDuration(Duration candidate, Duration fallback) {
        return candidate == null || candidate.isNegative() || candidate.isZero() ? fallback : candidate;
    }

    private void recordGet(String outcome) {
        metrics.increment(ChaosMeterNames.CACHE_GETS, "cache", name, ChaosMeterNames.TAG_OUTCOME, outcome);
    }

    /**
     * 判断当前缓存实例是否开启按租户上下文隔离缓存 key。
     *
     * @return 开启租户隔离时返回 {@code true}
     */
    public boolean isTenantIsolated() {
        return tenantIsolated;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public Object getNativeCache() {
        return l1Cache;
    }

    @Override
    public ValueWrapper get(Object key) {
        Object scopedKey = resolveScopedKey(key);
        return getScoped(scopedKey);
    }

    private ValueWrapper getScoped(Object scopedKey) {
        Object cached = l1Cache.getIfPresent(scopedKey);
        if (cached != null) {
            recordGet("l1_hit");
            return unwrapL1(cached);
        }
        ValueWrapper l2Wrapper = l2Cache.get(scopedKey);
        if (l2Wrapper == null) {
            recordGet("miss");
            return null;
        }
        recordGet("l2_hit");
        Object l2Value = l2Wrapper.get();
        if (l2Value == null) {
            if (cacheNullValues) {
                l1Cache.put(scopedKey, NullValue.INSTANCE);
                return new SimpleValueWrapper(null);
            }
            return null;
        }
        l1Cache.put(scopedKey, l2Value);
        return new SimpleValueWrapper(l2Value);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Class<T> type) {
        ValueWrapper wrapper = get(key);
        if (wrapper == null) {
            return null;
        }
        Object value = wrapper.get();
        if (value == null) {
            return null;
        }
        if (type != null && !type.isInstance(value)) {
            throw new IllegalStateException(
                    "Cached value is not of required type [" + type.getName() + "]: " + value.getClass().getName());
        }
        return (T) value;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Callable<T> valueLoader) {
        Object scopedKey = resolveScopedKey(key);
        ValueWrapper existing = getScoped(scopedKey);
        if (existing != null) {
            return (T) existing.get();
        }
        if (!singleFlight) {
            return loadAndPopulate(key, scopedKey, valueLoader);
        }
        Object flightKey = scopedKey == null ? NULL_KEY_SENTINEL : scopedKey;
        Thread currentThread = Thread.currentThread();
        InFlightLoad created = new InFlightLoad(currentThread);
        InFlightLoad existingFlight = inFlightLoads.putIfAbsent(flightKey, created);
        if (existingFlight == null) {
            try {
                ValueWrapper rechecked = getScoped(scopedKey);
                T result = rechecked != null ? (T) rechecked.get() : loadAndPopulate(key, scopedKey, valueLoader);
                created.future().complete(result);
                return result;
            } catch (RuntimeException | Error ex) {
                created.future().completeExceptionally(ex);
                throw ex;
            } finally {
                inFlightLoads.remove(flightKey, created);
            }
        }
        // 同线程重入同一 key 时直接回源，避免自身等待自身 Future 死锁；跨 key 调用因按精确 key 粒度隔离天然无 AB-BA 死锁
        if (existingFlight.ownerThread() == currentThread) {
            return loadAndPopulate(key, scopedKey, valueLoader);
        }
        try {
            return (T) existingFlight.future().get(SINGLE_FLIGHT_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ValueRetrievalException(key, valueLoader, ex);
        } catch (TimeoutException ex) {
            throw new ValueRetrievalException(key, valueLoader, ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof ValueRetrievalException vre) {
                throw vre;
            }
            throw new ValueRetrievalException(key, valueLoader, cause == null ? ex : cause);
        }
    }

    @Override
    public void put(Object key, Object value) {
        Object scopedKey = resolveScopedKey(key);
        putScoped(scopedKey, value, true);
    }

    private void putScoped(Object scopedKey, Object value, boolean broadcast) {
        if (value == null && !cacheNullValues) {
            evictScoped(scopedKey);
            return;
        }
        Object l1Entry = value == null ? NullValue.INSTANCE : value;
        // 活跃事务内延迟至 afterCommit 再同步写入 L2 与共享 L1，避免未提交数据通过共享 L1 泄漏给其他并发线程形成脏读
        boolean deferred = TransactionalCacheSynchronizer.registerIfActive(
                () -> {
                    l2Cache.put(scopedKey, value);
                    l1Cache.put(scopedKey, l1Entry);
                    if (broadcast) {
                        broadcastEvict(scopedKey);
                    }
                },
                null);
        if (!deferred) {
            l1Cache.put(scopedKey, l1Entry);
            l2Cache.put(scopedKey, value);
            if (broadcast) {
                broadcastEvict(scopedKey);
            }
        }
    }

    @Override
    public ValueWrapper putIfAbsent(Object key, Object value) {
        Object scopedKey = resolveScopedKey(key);
        if (value == null && !cacheNullValues) {
            return getScoped(scopedKey);
        }
        if (TransactionalCacheSynchronizer.isActive()) {
            ValueWrapper current = getScoped(scopedKey);
            if (current != null) {
                return current;
            }
            Object l1Entry = value == null ? NullValue.INSTANCE : value;
            TransactionalCacheSynchronizer.registerIfActive(
                    () -> {
                        ValueWrapper existing = l2Cache.putIfAbsent(scopedKey, value);
                        if (existing == null) {
                            l1Cache.put(scopedKey, l1Entry);
                            broadcastEvict(scopedKey);
                        } else {
                            cacheExistingInL1(scopedKey, existing);
                        }
                    },
                    null);
            return null;
        }
        ValueWrapper existing = l2Cache.putIfAbsent(scopedKey, value);
        if (existing == null) {
            if (value == null) {
                l1Cache.put(scopedKey, NullValue.INSTANCE);
            } else {
                l1Cache.put(scopedKey, value);
            }
            broadcastEvict(scopedKey);
            return null;
        }
        cacheExistingInL1(scopedKey, existing);
        return existing;
    }

    private void cacheExistingInL1(Object scopedKey, ValueWrapper existing) {
        Object existingVal = existing.get();
        if (existingVal == null && cacheNullValues) {
            l1Cache.put(scopedKey, NullValue.INSTANCE);
        } else if (existingVal != null) {
            l1Cache.put(scopedKey, existingVal);
        }
    }

    @Override
    public void evict(Object key) {
        evictScoped(resolveScopedKey(key));
    }

    private void evictScoped(Object scopedKey) {
        l1Cache.invalidate(scopedKey);
        boolean deferred = TransactionalCacheSynchronizer.registerIfActive(
                () -> {
                    l2Cache.evict(scopedKey);
                    l1Cache.invalidate(scopedKey);
                    broadcastEvict(scopedKey);
                },
                () -> l1Cache.invalidate(scopedKey));
        if (!deferred) {
            l2Cache.evict(scopedKey);
            broadcastEvict(scopedKey);
        }
    }

    @Override
    public boolean evictIfPresent(Object key) {
        Object scopedKey = resolveScopedKey(key);
        boolean l1Present = l1Cache.asMap().remove(scopedKey) != null;
        boolean deferred = TransactionalCacheSynchronizer.registerIfActive(
                () -> {
                    l2Cache.evict(scopedKey);
                    l1Cache.invalidate(scopedKey);
                    broadcastEvict(scopedKey);
                },
                () -> l1Cache.invalidate(scopedKey));
        if (deferred) {
            return l1Present || l2Cache.get(scopedKey) != null;
        }
        boolean l2Evicted = l2Cache.evictIfPresent(scopedKey);
        if (l2Evicted || l1Present) {
            broadcastEvict(scopedKey);
            return true;
        }
        return false;
    }

    @Override
    public void clear() {
        l1Cache.invalidateAll();
        boolean deferred = TransactionalCacheSynchronizer.registerIfActive(
                () -> {
                    l2Cache.clear();
                    l1Cache.invalidateAll();
                    broadcastClear();
                },
                l1Cache::invalidateAll);
        if (!deferred) {
            l2Cache.clear();
            broadcastClear();
        }
    }

    /**
     * 仅淘汰本地 L1 缓存中的指定 key（供远端实例失效广播回调使用，不操作 L2 且不再广播）。
     */
    public void evictLocal(Object key) {
        if (key instanceof TwoLevelCacheInvalidationMessage.OpaqueKey opaque) {
            l1Cache.asMap().keySet().removeIf(candidate -> opaque.text().equals(String.valueOf(candidate)));
            return;
        }
        if (key != null) {
            l1Cache.invalidate(key);
        }
    }

    /**
     * 仅清空本地 L1 缓存（供远端实例清空广播回调使用，不操作 L2 且不再广播）。
     */
    public void clearLocal() {
        l1Cache.invalidateAll();
    }

    private Object resolveScopedKey(Object rawKey) {
        if (!tenantIsolated) {
            return rawKey;
        }
        String rawTenantId = RequestContext.tenantId();
        String tenantId = rawTenantId == null ? "" : rawTenantId.trim();
        if (!tenantId.isEmpty()) {
            return "t:" + tenantId + ":" + rawKey;
        }
        if (rawKey instanceof String text && (text.startsWith("t:") || text.startsWith("global:"))) {
            return "global:" + text;
        }
        return rawKey;
    }

    private void broadcastEvict(Object scopedKey) {
        TwoLevelCacheInvalidator invalidator = invalidatorSupplier.get();
        if (invalidator != null) {
            invalidator.publish(TwoLevelCacheInvalidationMessage.evict(originId, name, scopedKey));
        }
    }

    private void broadcastClear() {
        TwoLevelCacheInvalidator invalidator = invalidatorSupplier.get();
        if (invalidator != null) {
            invalidator.publish(TwoLevelCacheInvalidationMessage.clear(originId, name));
        }
    }

    private <T> T loadAndPopulate(Object rawKey, Object scopedKey, Callable<T> valueLoader) {
        T loaded;
        try {
            loaded = valueLoader.call();
        } catch (Throwable ex) {
            throw new ValueRetrievalException(rawKey, valueLoader, ex);
        }
        if (loaded != null || cacheNullValues) {
            // 读穿透回源仅回填缺失条目，无需向其他节点广播失效通知避免放大 Redis Pub/Sub 流量
            putScoped(scopedKey, loaded, false);
        }
        return loaded;
    }

    private ValueWrapper unwrapL1(Object cached) {
        return cached == NullValue.INSTANCE ? new SimpleValueWrapper(null) : new SimpleValueWrapper(cached);
    }

    private record InFlightLoad(Thread ownerThread, CompletableFuture<Object> future) {
        private InFlightLoad(Thread ownerThread) {
            this(ownerThread, new CompletableFuture<>());
        }
    }

    /**
     * L1 Caffeine 不支持直接存入 {@code null}，用哨兵标记已缓存的空结果。
     */
    private static final class NullValue implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
        private static final NullValue INSTANCE = new NullValue();
    }
}
