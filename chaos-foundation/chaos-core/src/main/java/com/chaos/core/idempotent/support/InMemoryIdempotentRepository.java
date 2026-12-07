package com.chaos.core.idempotent.support;

import com.chaos.core.idempotent.IdempotentRepository;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 基于本地内存的幂等 key 存储。
 *
 * <p>该实现适合开发和单机场景。集群部署时应替换为 Redis 等集中式存储实现。</p>
 *
 * <p>容量策略：达到 {@code maxKeys} 时先清理过期 key，仍然不足则淘汰最早写入的 key，
 * 而不是拒绝所有新 key。原实现容量耗尽后对所有新请求返回 409，攻击者只需用随机
 * Idempotency-Key 刷满容量即可让全站写接口不可用。</p>
 *
 * <p>性能策略：过期清理按插入顺序从队头摊销执行，单次操作不再全量扫描 map。</p>
 *
 * <p>持有者语义：每次占位生成随机令牌，{@link #release(String, String)} 只删除仍由该令牌持有的占位。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class InMemoryIdempotentRepository implements IdempotentRepository {

    private static final System.Logger log = System.getLogger(InMemoryIdempotentRepository.class.getName());
    private static final int DEFAULT_MAX_KEYS = 10_000;

    /**
     * 单次写入最多顺带清理的过期条目数，限制最坏情况下的锁持有时间。
     */
    private static final int MAX_EXPIRED_EVICTIONS_PER_CALL = 64;

    /**
     * 按写入顺序排列的 key → 占位（过期时间毫秒 + 持有者令牌）。只在持有对象锁时访问。
     */
    private final LinkedHashMap<String, Holder> keys = new LinkedHashMap<>();

    private final int maxKeys;

    /**
     * 创建默认容量的本地内存幂等仓储。
     */
    public InMemoryIdempotentRepository() {
        this(DEFAULT_MAX_KEYS);
    }

    /**
     * 创建指定最大 key 数的本地内存幂等仓储。
     *
     * @param maxKeys 最大保留 key 数
     */
    public InMemoryIdempotentRepository(int maxKeys) {
        this.maxKeys = Math.max(maxKeys, 1);
    }

    /**
     * 保存尚未存在的幂等 key。
     */
    @Override
    public boolean saveIfAbsent(String key, Duration ttl) {
        return acquire(key, ttl).isPresent();
    }

    @Override
    public synchronized void save(String key, Duration ttl) {
        Objects.requireNonNull(key, "key must not be null");
        Objects.requireNonNull(ttl, "ttl must not be null");
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("idempotent ttl must be positive");
        }
        long now = System.currentTimeMillis();
        keys.remove(key);
        ensureCapacity(now);
        keys.put(key, new Holder(now + ttl.toMillis(), UUID.randomUUID().toString()));
    }

    @Override
    public synchronized boolean exists(String key) {
        if (key == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        Holder existing = keys.get(key);
        if (existing == null) {
            return false;
        }
        if (existing.expireAt() < now) {
            keys.remove(key);
            return false;
        }
        return true;
    }

    /**
     * 原子占位并返回随机持有者令牌。
     */
    @Override
    public synchronized Optional<String> acquire(String key, Duration ttl) {
        Objects.requireNonNull(key, "key must not be null");
        Objects.requireNonNull(ttl, "ttl must not be null");
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("idempotent ttl must be positive");
        }
        long now = System.currentTimeMillis();
        Holder existing = keys.get(key);
        if (existing != null) {
            if (existing.expireAt() >= now) {
                return Optional.empty();
            }
            keys.remove(key);
        }
        ensureCapacity(now);
        String token = UUID.randomUUID().toString();
        keys.put(key, new Holder(now + ttl.toMillis(), token));
        return Optional.of(token);
    }

    private void ensureCapacity(long now) {
        evictExpired(now, MAX_EXPIRED_EVICTIONS_PER_CALL);
        if (keys.size() >= maxKeys) {
            evictExpired(now, Integer.MAX_VALUE);
        }
        if (keys.size() >= maxKeys) {
            Iterator<String> iterator = keys.keySet().iterator();
            iterator.next();
            iterator.remove();
            log.log(System.Logger.Level.WARNING,
                    "InMemoryIdempotentRepository capacity reached (maxKeys={0}), evicted the oldest key", maxKeys);
        }
    }

    /**
     * 仅当占位仍由 {@code ownerToken} 持有时删除。
     */
    @Override
    public synchronized void release(String key, String ownerToken) {
        if (key == null) {
            return;
        }
        Holder existing = keys.get(key);
        if (existing != null && existing.token().equals(ownerToken)) {
            keys.remove(key);
        }
    }

    @Override
    public synchronized void remove(String key) {
        if (key != null) {
            keys.remove(key);
        }
    }

    /**
     * 返回当前保留的 key 数量（测试和诊断用）。
     */
    public synchronized int size() {
        return keys.size();
    }

    /**
     * 从最早写入的条目开始清理过期 key。
     *
     * <p>不同 key 的 TTL 可能不同，队头未过期不代表后续都未过期；这里只做摊销清理，
     * 未被清理的过期 key 会在命中时或容量不足时被移除，不影响正确性。</p>
     */
    private void evictExpired(long now, int limit) {
        Iterator<Map.Entry<String, Holder>> iterator = keys.entrySet().iterator();
        int inspected = 0;
        while (iterator.hasNext() && inspected < limit) {
            Map.Entry<String, Holder> entry = iterator.next();
            inspected++;
            if (entry.getValue().expireAt() < now) {
                iterator.remove();
            }
        }
    }

    /**
     * 占位记录。
     *
     * @param expireAt 过期时间，epoch 毫秒
     * @param token 持有者令牌
     */
    private record Holder(long expireAt, String token) {
    }
}
