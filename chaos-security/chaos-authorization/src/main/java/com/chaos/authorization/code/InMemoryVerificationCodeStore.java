package com.chaos.authorization.code;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于本地内存的验证码存储实现（单实例开发与测试环境；多实例部署时各实例不共享验证码）。
 *
 * @author Michael
 * @since 4.3.0
 */
public class InMemoryVerificationCodeStore implements VerificationCodeStore {

    private static final int DEFAULT_MAX_ENTRIES = 10_000;

    private final int maxEntries;

    private final Clock clock;

    private final ConcurrentHashMap<String, Entry> codes = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<String, Instant> cooldowns = new ConcurrentHashMap<>();

    /**
     * 创建默认容量的内存验证码存储。
     */
    public InMemoryVerificationCodeStore() {
        this(DEFAULT_MAX_ENTRIES, Clock.systemUTC());
    }

    /**
     * 创建指定容量的内存验证码存储。
     *
     * @param maxEntries 最大容量
     */
    public InMemoryVerificationCodeStore(int maxEntries) {
        this(maxEntries, Clock.systemUTC());
    }

    /**
     * 创建支持时钟注入的内存验证码存储。
     *
     * @param maxEntries 最大容量
     * @param clock 时钟
     */
    public InMemoryVerificationCodeStore(int maxEntries, Clock clock) {
        this.maxEntries = Math.max(1, maxEntries);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public boolean tryAcquireSendCooldown(String tenant, String target, Duration cooldown) {
        if (cooldown == null || cooldown.isZero() || cooldown.isNegative()) {
            return true;
        }
        String key = scopeKey(tenant, target);
        Instant now = clock.instant();
        if (cooldowns.size() >= maxEntries) {
            cooldowns.entrySet().removeIf(entry -> !entry.getValue().isAfter(now));
        }
        AtomicBoolean acquired = new AtomicBoolean(false);
        cooldowns.compute(key, (k, expiresAt) -> {
            if (expiresAt != null && expiresAt.isAfter(now)) {
                return expiresAt;
            }
            acquired.set(true);
            return now.plus(cooldown);
        });
        return acquired.get();
    }

    @Override
    public void releaseSendCooldown(String tenant, String target) {
        cooldowns.remove(scopeKey(tenant, target));
    }

    @Override
    public void save(String tenant, String target, String codeDigest, Duration ttl) {
        if (target == null || target.isBlank() || codeDigest == null || codeDigest.isBlank()) {
            return;
        }
        Duration effectiveTtl = (ttl == null || ttl.isZero() || ttl.isNegative())
                ? Duration.ofMinutes(5)
                : ttl;
        Instant now = clock.instant();
        if (codes.size() >= maxEntries) {
            codes.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
            if (codes.size() >= maxEntries) {
                throw new IllegalStateException("Local verification code store capacity exceeded");
            }
        }
        codes.put(scopeKey(tenant, target), new Entry(codeDigest, now.plus(effectiveTtl)));
    }

    @Override
    public boolean consume(String tenant, String target, String codeDigest) {
        if (target == null || target.isBlank() || codeDigest == null || codeDigest.isBlank()) {
            return false;
        }
        String key = scopeKey(tenant, target);
        Instant now = clock.instant();
        AtomicBoolean matched = new AtomicBoolean(false);
        codes.computeIfPresent(key, (k, entry) -> {
            if (!entry.expiresAt().isAfter(now)) {
                return null;
            }
            boolean equal = MessageDigest.isEqual(
                    entry.codeDigest().getBytes(StandardCharsets.UTF_8),
                    codeDigest.getBytes(StandardCharsets.UTF_8));
            if (equal) {
                matched.set(true);
                return null;
            }
            return entry;
        });
        return matched.get();
    }

    private static String scopeKey(String tenant, String target) {
        String normalizedTenant = tenant == null ? "" : tenant.trim();
        String normalizedTarget = target == null ? "" : target.trim();
        return normalizedTenant + ":" + normalizedTarget;
    }

    private record Entry(String codeDigest, Instant expiresAt) {
    }
}
