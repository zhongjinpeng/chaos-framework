package com.chaos.ai.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内 token 计数，只适用于单实例开发环境：多实例时各自计数，配额会被放大；重启后清零。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class InMemoryTokenUsageStore implements TokenUsageStore {

    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final Clock clock;

    public InMemoryTokenUsageStore() {
        this(Clock.systemUTC());
    }

    public InMemoryTokenUsageStore(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public long get(String key) {
        Counter counter = counters.get(key);
        return counter == null || counter.expired(clock.instant()) ? 0 : counter.value;
    }

    @Override
    public long add(String key, long tokens, Duration ttl) {
        Instant now = clock.instant();
        counters.values().removeIf(counter -> counter.expired(now));
        long[] result = new long[1];
        counters.compute(key, (ignored, existing) -> {
            Counter next = existing == null || existing.expired(now) ? new Counter(now.plus(ttl)) : existing;
            next.value += tokens;
            result[0] = next.value;
            return next;
        });
        return result[0];
    }

    private static final class Counter {

        private final Instant expiresAt;
        private volatile long value;

        Counter(Instant expiresAt) {
            this.expiresAt = expiresAt;
        }

        boolean expired(Instant now) {
            return !now.isBefore(expiresAt);
        }
    }
}
