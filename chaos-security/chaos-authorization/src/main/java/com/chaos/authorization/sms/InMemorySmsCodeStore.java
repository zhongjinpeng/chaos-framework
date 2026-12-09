package com.chaos.authorization.sms;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于本地内存的短信验证码存储实现（单实例开发与测试环境）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class InMemorySmsCodeStore implements SmsCodeStore {

    private static final int DEFAULT_MAX_ENTRIES = 10_000;

    private final int maxEntries;

    private final Clock clock;

    private final ConcurrentHashMap<String, Entry> codes = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<String, Instant> cooldowns = new ConcurrentHashMap<>();

    /**
     * 创建默认容量的内存短信验证码存储。
     */
    public InMemorySmsCodeStore() {
        this(DEFAULT_MAX_ENTRIES, Clock.systemUTC());
    }

    /**
     * 创建指定容量的内存短信验证码存储。
     *
     * @param maxEntries 最大容量
     */
    public InMemorySmsCodeStore(int maxEntries) {
        this(maxEntries, Clock.systemUTC());
    }

    /**
     * 创建支持时钟注入的内存短信验证码存储。
     *
     * @param maxEntries 最大容量
     * @param clock 时钟
     */
    public InMemorySmsCodeStore(int maxEntries, Clock clock) {
        this.maxEntries = Math.max(1, maxEntries);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public boolean tryAcquireSendCooldown(String tenant, String mobile, Duration cooldown) {
        if (cooldown == null || cooldown.isZero() || cooldown.isNegative()) {
            return true;
        }
        String key = scopeKey(tenant, mobile);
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
    public void releaseSendCooldown(String tenant, String mobile) {
        cooldowns.remove(scopeKey(tenant, mobile));
    }

    @Override
    public void save(String tenant, String mobile, String codeDigest, Duration ttl) {
        if (mobile == null || mobile.isBlank() || codeDigest == null || codeDigest.isBlank()) {
            return;
        }
        Duration effectiveTtl = (ttl == null || ttl.isZero() || ttl.isNegative())
                ? Duration.ofMinutes(5)
                : ttl;
        Instant now = clock.instant();
        if (codes.size() >= maxEntries) {
            codes.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
            if (codes.size() >= maxEntries) {
                throw new IllegalStateException("Local sms code store capacity exceeded");
            }
        }
        codes.put(scopeKey(tenant, mobile), new Entry(codeDigest, now.plus(effectiveTtl)));
    }

    @Override
    public boolean consume(String tenant, String mobile, String codeDigest) {
        if (mobile == null || mobile.isBlank() || codeDigest == null || codeDigest.isBlank()) {
            return false;
        }
        String key = scopeKey(tenant, mobile);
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

    private static String scopeKey(String tenant, String mobile) {
        String normalizedTenant = tenant == null ? "" : tenant.trim();
        String normalizedMobile = mobile == null ? "" : mobile.trim();
        return normalizedTenant + ":" + normalizedMobile;
    }

    private record Entry(String codeDigest, Instant expiresAt) {
    }
}
