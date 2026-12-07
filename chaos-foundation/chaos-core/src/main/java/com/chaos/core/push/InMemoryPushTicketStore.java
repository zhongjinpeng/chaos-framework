package com.chaos.core.push;

import com.chaos.core.annotation.Beta;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内 SSE 一次性连接票据存储（仅适用于单实例开发与测试环境）。
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class InMemoryPushTicketStore implements PushTicketStore {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Clock clock;

    private final int maxSize;

    private final Map<String, PushTicket> tickets = new ConcurrentHashMap<>();

    /**
     * 使用系统 UTC 时钟与默认容量（10,000）创建内存票据存储。
     */
    public InMemoryPushTicketStore() {
        this(Clock.systemUTC(), 10_000);
    }

    /**
     * 使用指定时钟与容量上限创建内存票据存储。
     *
     * @param clock 时钟
     * @param maxSize 最大未消费票据数
     */
    public InMemoryPushTicketStore(Clock clock, int maxSize) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.maxSize = Math.max(64, maxSize);
    }

    @Override
    public PushTicket issue(String tenantId, String userId, Duration ttl) {
        Objects.requireNonNull(ttl, "ttl must not be null");
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        Instant now = clock.instant();
        if (tickets.size() >= maxSize) {
            tickets.entrySet().removeIf(entry -> entry.getValue().isExpired(now));
            if (tickets.size() >= maxSize) {
                throw new IllegalStateException("Push ticket store capacity exceeded: " + maxSize);
            }
        }
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        PushTicket issued = new PushTicket(token, tenantId, userId, now.plus(ttl));
        tickets.put(token, issued);
        return issued;
    }

    @Override
    public Optional<PushTicket> consume(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return Optional.empty();
        }
        PushTicket removed = tickets.remove(ticket);
        if (removed == null || removed.isExpired(clock.instant())) {
            return Optional.empty();
        }
        return Optional.of(removed);
    }
}
