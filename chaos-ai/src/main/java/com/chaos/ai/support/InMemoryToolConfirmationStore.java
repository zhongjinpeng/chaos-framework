package com.chaos.ai.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内存储，只适用于单实例：多实例时确认请求可能落到没有该记录的实例。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class InMemoryToolConfirmationStore implements ToolConfirmationStore {

    private final Map<String, ToolConfirmation> confirmations = new ConcurrentHashMap<>();
    private final Map<String, StoredOutcome> outcomes = new ConcurrentHashMap<>();
    private final Clock clock;

    public InMemoryToolConfirmationStore(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void save(ToolConfirmation confirmation, Duration ttl) {
        confirmations.values().removeIf(this::expired);
        confirmations.put(confirmation.id(), confirmation);
    }

    @Override
    public Optional<ToolConfirmation> find(String id) {
        return Optional.ofNullable(confirmations.get(id)).filter(confirmation -> !expired(confirmation));
    }

    @Override
    public boolean remove(String id) {
        return confirmations.remove(id) != null;
    }

    @Override
    public void saveOutcome(ToolConfirmationOutcome outcome, Duration ttl) {
        outcomes.values().removeIf(stored -> !clock.instant().isBefore(stored.expiresAt()));
        outcomes.put(outcome.confirmationId(), new StoredOutcome(outcome, clock.instant().plus(ttl)));
    }

    @Override
    public Optional<ToolConfirmationOutcome> findOutcome(String id) {
        return Optional.ofNullable(outcomes.get(id)).filter(stored -> clock.instant().isBefore(stored.expiresAt()))
                .map(StoredOutcome::outcome);
    }

    private record StoredOutcome(ToolConfirmationOutcome outcome, Instant expiresAt) {
    }

    private boolean expired(ToolConfirmation confirmation) {
        return !clock.instant().isBefore(confirmation.expiresAt());
    }
}
