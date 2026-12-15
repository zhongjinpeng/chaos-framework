package com.chaos.authorization.token;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于本地内存的 refresh token 重放墓碑存储（单实例开发与测试回退实现）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class InMemoryRefreshTokenTombstoneStore implements RefreshTokenTombstoneStore {

    private static final int DEFAULT_MAX_ENTRIES = 10_000;

    private final int maxEntries;

    private final Clock clock;

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<String, Instant> claims = new ConcurrentHashMap<>();

    /**
     * 创建默认容量的内存墓碑存储。
     */
    public InMemoryRefreshTokenTombstoneStore() {
        this(DEFAULT_MAX_ENTRIES, Clock.systemUTC());
    }

    /**
     * 创建指定容量的内存墓碑存储。
     *
     * @param maxEntries 最大容量
     */
    public InMemoryRefreshTokenTombstoneStore(int maxEntries) {
        this(maxEntries, Clock.systemUTC());
    }

    /**
     * 创建支持测试时钟注入的内存墓碑存储。
     *
     * @param maxEntries 最大容量
     * @param clock 时钟
     */
    public InMemoryRefreshTokenTombstoneStore(int maxEntries, Clock clock) {
        this.maxEntries = Math.max(1, maxEntries);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public void put(String tokenHash, RefreshTokenTombstone tombstone, Duration ttl) {
        if (tokenHash == null || tokenHash.isBlank() || tombstone == null) {
            return;
        }
        Duration effectiveTtl = (ttl == null || ttl.isNegative() || ttl.isZero())
                ? Duration.ofDays(30)
                : ttl;
        Instant now = clock.instant();
        if (entries.size() >= maxEntries) {
            entries.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
            if (entries.size() >= maxEntries) {
                entries.clear();
            }
        }
        entries.put(tokenHash, new Entry(tombstone, now.plus(effectiveTtl)));
    }

    @Override
    public RefreshTokenTombstone consume(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return null;
        }
        Entry removed = entries.remove(tokenHash);
        if (removed == null || !removed.expiresAt().isAfter(clock.instant())) {
            return null;
        }
        return removed.tombstone();
    }

    @Override
    public boolean tryClaim(String tokenHash, Duration ttl) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return true;
        }
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttl == null || ttl.isNegative() || ttl.isZero() ? Duration.ofMinutes(1) : ttl);
        if (claims.size() >= maxEntries) {
            claims.entrySet().removeIf(entry -> !entry.getValue().isAfter(now));
        }
        Instant previous = claims.putIfAbsent(tokenHash, expiresAt);
        if (previous == null) {
            return true;
        }
        return !previous.isAfter(now) && claims.replace(tokenHash, previous, expiresAt);
    }

    @Override
    public void releaseClaim(String tokenHash) {
        if (tokenHash != null) {
            claims.remove(tokenHash);
        }
    }

    private record Entry(RefreshTokenTombstone tombstone, Instant expiresAt) {
    }
}
