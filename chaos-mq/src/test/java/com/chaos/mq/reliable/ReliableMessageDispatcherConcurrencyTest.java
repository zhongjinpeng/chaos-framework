package com.chaos.mq.reliable;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.MessagePublisher;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * 派发器批内并发发送测试。
 */
class ReliableMessageDispatcherConcurrencyTest {

    private static final Instant NOW = Instant.parse("2026-05-24T01:00:00Z");

    private final Map<String, ReliableMessage> completed = new ConcurrentHashMap<>();

    @Test
    void unkeyedMessagesShouldBePublishedConcurrentlyWithinTheLimit() {
        CountDownLatch bothInFlight = new CountDownLatch(4);
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        MessagePublisher publisher = message -> {
            peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            bothInFlight.countDown();
            await(bothInFlight);
            inFlight.decrementAndGet();
        };

        int count = dispatcher(batch(8, null), publisher, Clock.fixed(NOW, ZoneOffset.UTC), 4).dispatchDueMessages(10);

        assertThat(count).isEqualTo(8);
        assertThat(bothInFlight.getCount()).isZero();
        assertThat(peak.get()).isEqualTo(4);
        assertThat(completed.values()).hasSize(8).allMatch(it -> it.status() == ReliableMessageStatus.SENT);
    }

    @Test
    void sameOrderingKeyShouldKeepClaimOrderAndFailuresShouldStayIsolated() {
        List<ReliableMessage> messages = new ArrayList<>(batch(20, "order-1"));
        messages.addAll(batch(5, null));
        List<String> keyed = Collections.synchronizedList(new ArrayList<>());
        MessagePublisher publisher = message -> {
            if (message.orderingKey() != null) {
                keyed.add(message.messageId());
            } else if (message.messageId().endsWith("-3")) {
                throw new IllegalStateException("broker down");
            }
        };

        dispatcher(messages, publisher, Clock.fixed(NOW, ZoneOffset.UTC), 8).dispatchDueMessages(100);

        assertThat(keyed).containsExactlyElementsOf(
                batch(20, "order-1").stream().map(it -> it.message().messageId()).toList());
        assertThat(completed.get("null-3").status()).isEqualTo(ReliableMessageStatus.RETRYING);
        assertThat(completed.values()).filteredOn(it -> it.status() == ReliableMessageStatus.SENT).hasSize(24);
    }

    @Test
    void messagesNotSentBeforeHalfOfTheClaimTimeoutShouldBeReleased() {
        AtomicReference<Instant> now = new AtomicReference<>(NOW);
        MessagePublisher publisher = message -> now.set(NOW.plus(Duration.ofMinutes(4)));

        dispatcher(batch(3, "order-1"), publisher, new MutableClock(now), 4).dispatchDueMessages(10);

        assertThat(completed.get("order-1-0").status()).isEqualTo(ReliableMessageStatus.SENT);
        assertThat(completed.get("order-1-1").status()).isEqualTo(ReliableMessageStatus.PENDING);
        assertThat(completed.get("order-1-2").status()).isEqualTo(ReliableMessageStatus.PENDING);
        assertThat(completed.get("order-1-2").retryTimes()).isZero();
    }

    private ReliableMessageDispatcher dispatcher(List<ReliableMessage> messages, MessagePublisher publisher,
            Clock clock, int concurrency) {
        OutboxMessageRepository repository = new OutboxMessageRepository() {
            @Override
            public void save(ReliableMessage message) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Optional<ReliableMessage> findByMessageId(String messageId) {
                return Optional.empty();
            }

            @Override
            public List<ReliableMessage> findDueMessages(Instant now, int limit) {
                return messages;
            }

            @Override
            public List<ReliableMessage> claimDueMessages(Instant now, int limit) {
                return messages;
            }

            @Override
            public void update(ReliableMessage message) {
                completed.put(message.message().messageId(), message);
            }
        };
        return new ReliableMessageDispatcher(repository, publisher, null, null, clock, 3, Duration.ofMinutes(5),
                null, concurrency);
    }

    private static List<ReliableMessage> batch(int size, String orderingKey) {
        List<ReliableMessage> messages = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            messages.add(ReliableMessage.pending(new MessageEnvelope<>(orderingKey + "-" + i, "topic", null, "body",
                    orderingKey == null ? Map.of() : Map.of(MessageHeaders.ORDERING_KEY, orderingKey), NOW)));
        }
        return messages;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> now;

        private MutableClock(AtomicReference<Instant> now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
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
    }
}
