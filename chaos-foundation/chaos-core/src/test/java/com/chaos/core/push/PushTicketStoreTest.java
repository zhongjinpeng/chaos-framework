package com.chaos.core.push;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * {@link InMemoryPushTicketStore} 与 {@link PushMessage} 单元测试。
 */
class PushTicketStoreTest {

    @Test
    void shouldIssueAndConsumeTicketOnce() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-06-01T00:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        InMemoryPushTicketStore store = new InMemoryPushTicketStore(clock, 64);

        PushTicket issued = store.issue("tenant-a", "user-1", Duration.ofSeconds(30));
        assertEquals("tenant-a", issued.tenantId());
        assertEquals("user-1", issued.userId());

        assertEquals(Optional.of(issued), store.consume(issued.ticket()));
        // 一次性消费：第二次必须为空
        assertTrue(store.consume(issued.ticket()).isEmpty());
        assertTrue(store.consume("").isEmpty());
        assertTrue(store.consume(null).isEmpty());
    }

    @Test
    void shouldRejectExpiredTicketAndInvalidArguments() {
        Instant fixed = Instant.parse("2026-06-01T00:00:00Z");
        Clock clock = Clock.fixed(fixed, ZoneOffset.UTC);
        InMemoryPushTicketStore store = new InMemoryPushTicketStore(clock, 64);

        assertThrows(IllegalArgumentException.class,
                () -> store.issue("tenant-a", "", Duration.ofSeconds(10)));
        assertThrows(IllegalArgumentException.class,
                () -> store.issue("tenant-a", "u1", Duration.ZERO));

        PushTicket ticket = new PushTicket("tk-1", "t1", "u1", fixed.minusSeconds(1));
        assertTrue(ticket.isExpired(fixed));

        PushMessage msg = new PushMessage("t1", "u1", "order.paid", "{}").withId("evt-1");
        assertEquals("evt-1", msg.id());
        assertNull(new PushMessage("  ", "t1", "u1", "order.paid", "{}").id());
    }
}
