package com.chaos.security.api.signature;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单进程内存 nonce 存储，只用于开发和测试；多实例部署时无法阻止跨实例重放，生产环境会被生产安全检查拒绝。
 *
 * <p>条目数超过上限时先清理过期条目，仍超限则拒绝新请求（返回 {@code false}），避免被随机 nonce 撑爆内存。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class InMemoryNonceStore implements NonceStore {

    private static final int DEFAULT_MAX_ENTRIES = 100_000;

    private final Map<String, Instant> entries = new ConcurrentHashMap<>();

    private final Clock clock;

    private final int maxEntries;

    /**
     * 创建默认上限 10 万条的内存存储。
     */
    public InMemoryNonceStore() {
        this(Clock.systemUTC(), DEFAULT_MAX_ENTRIES);
    }

    /**
     * 创建内存存储。
     *
     * @param clock 时钟
     * @param maxEntries 最大条目数
     */
    public InMemoryNonceStore(Clock clock, int maxEntries) {
        this.clock = clock;
        this.maxEntries = Math.max(maxEntries, 1);
    }

    @Override
    public boolean markIfAbsent(String appKey, String nonce, Duration ttl) {
        Instant now = clock.instant();
        if (entries.size() >= maxEntries) {
            removeExpired(now);
            if (entries.size() >= maxEntries) {
                return false;
            }
        }
        String key = appKey + ":" + nonce;
        Instant expiresAt = now.plus(ttl);
        Instant previous = entries.putIfAbsent(key, expiresAt);
        if (previous == null) {
            return true;
        }
        // 已过期的记录视为不存在，用新的过期时间替换。
        return previous.isBefore(now) && entries.replace(key, previous, expiresAt);
    }

    private void removeExpired(Instant now) {
        Iterator<Map.Entry<String, Instant>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue().isBefore(now)) {
                iterator.remove();
            }
        }
    }
}
