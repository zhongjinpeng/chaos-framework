package com.chaos.authorization.mfa;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 进程内存储，只适用于单实例开发与测试环境。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class InMemoryMfaChallengeStore implements MfaChallengeStore {

    private final Map<String, Pending> challenges = new HashMap<>();
    private final Map<String, Instant> claims = new HashMap<>();
    private final Clock clock;

    public InMemoryMfaChallengeStore(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public synchronized void save(MfaChallenge challenge, Duration ttl) {
        Instant now = clock.instant();
        challenges.values().removeIf(pending -> !now.isBefore(pending.expiresAt));
        challenges.put(challenge.id(), new Pending(challenge, now.plus(ttl)));
    }

    @Override
    public synchronized Optional<MfaChallenge> attempt(String id, int maxAttempts) {
        Pending pending = challenges.get(id);
        if (pending == null || !clock.instant().isBefore(pending.expiresAt) || pending.attempts >= maxAttempts) {
            return Optional.empty();
        }
        pending.attempts++;
        return Optional.of(pending.challenge);
    }

    @Override
    public synchronized boolean remove(String id) {
        return challenges.remove(id) != null;
    }

    @Override
    public synchronized boolean claimOnce(String key, Duration ttl) {
        Instant now = clock.instant();
        claims.values().removeIf(expiresAt -> !now.isBefore(expiresAt));
        return claims.putIfAbsent(key, now.plus(ttl)) == null;
    }

    private static final class Pending {

        private final MfaChallenge challenge;
        private final Instant expiresAt;
        private int attempts;

        private Pending(MfaChallenge challenge, Instant expiresAt) {
            this.challenge = challenge;
            this.expiresAt = expiresAt;
        }
    }
}
