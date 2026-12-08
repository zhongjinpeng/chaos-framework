package com.chaos.mq.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.jdbc.JdbcOutboxMessageRepository;
import com.chaos.mq.reliable.FixedRetryBackoffStrategy;
import com.chaos.mq.reliable.ReliableMessage;
import com.chaos.mq.reliable.ReliableMessageDispatcher;
import com.chaos.mq.reliable.ReliableMessageStatus;
import com.chaos.test.containers.ChaosContainers;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 真实 MySQL 下 {@link JdbcOutboxMessageRepository} 并发抢占、重试退避、死信转移与死信重放集成测试。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class JdbcOutboxMySqlIT {

    @Container
    private static final MySQLContainer<?> MYSQL = ChaosContainers.mysql();

    private static JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    static void setUpSchema() {
        DataSource dataSource = new DriverManagerDataSource(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-mq-outbox-schema-mysql.sql"))
                .execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void cleanTable() {
        jdbcTemplate.update("delete from chaos_mq_outbox");
    }

    @Test
    void concurrentInstancesShouldClaimDisjointMessagesWithoutDuplication() throws Exception {
        Instant baseTime = Instant.parse("2026-12-07T08:00:00Z");
        JdbcOutboxMessageRepository writer = new JdbcOutboxMessageRepository(
                jdbcTemplate, objectMapper, "chaos_mq_outbox");
        int totalMessages = 24;
        for (int i = 0; i < totalMessages; i++) {
            MessageEnvelope<Map<String, Object>> envelope = new MessageEnvelope<>(
                    "msg-conc-" + i,
                    "order.events",
                    "CREATED",
                    Map.of("orderId", i),
                    Map.of("x-tenant-id", "t1"),
                    baseTime);
            writer.save(ReliableMessage.pending(envelope));
        }

        JdbcOutboxMessageRepository nodeA = new JdbcOutboxMessageRepository(
                jdbcTemplate, objectMapper, "chaos_mq_outbox");
        JdbcOutboxMessageRepository nodeB = new JdbcOutboxMessageRepository(
                jdbcTemplate, objectMapper, "chaos_mq_outbox");

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<List<ReliableMessage>> futureA = pool.submit(() -> {
                ready.countDown();
                assertThat(go.await(5, TimeUnit.SECONDS)).isTrue();
                return nodeA.claimDueMessages(baseTime.plusSeconds(1), totalMessages, baseTime.minusSeconds(300));
            });
            Future<List<ReliableMessage>> futureB = pool.submit(() -> {
                ready.countDown();
                assertThat(go.await(5, TimeUnit.SECONDS)).isTrue();
                return nodeB.claimDueMessages(baseTime.plusSeconds(1), totalMessages, baseTime.minusSeconds(300));
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            List<ReliableMessage> claimedA = futureA.get(10, TimeUnit.SECONDS);
            List<ReliableMessage> claimedB = futureB.get(10, TimeUnit.SECONDS);

            Set<String> idsA = new LinkedHashSet<>(claimedA.stream().map(m -> m.message().messageId()).toList());
            Set<String> idsB = new LinkedHashSet<>(claimedB.stream().map(m -> m.message().messageId()).toList());
            assertThat(idsA).doesNotContainAnyElementsOf(idsB);

            Set<String> union = new LinkedHashSet<>(idsA);
            union.addAll(idsB);
            assertThat(union).hasSize(totalMessages);

            // 非 claim_owner 节点无权覆盖其他节点抢占的消息状态
            if (!claimedA.isEmpty()) {
                ReliableMessage sample = claimedA.getFirst();
                assertThat(nodeB.completeClaim(sample.sent())).isFalse();
                assertThat(nodeA.completeClaim(sample.sent())).isTrue();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void shouldEnforceRetryBackoffTransitionToDeadLetterAndSupportReplayOnMySql() {
        Instant t0 = Instant.parse("2026-12-07T09:00:00Z");
        MutableClock clock = new MutableClock(t0);
        JdbcOutboxMessageRepository repository = new JdbcOutboxMessageRepository(
                jdbcTemplate, objectMapper, "chaos_mq_outbox");

        MessageEnvelope<String> envelope = new MessageEnvelope<>(
                "msg-dlq-1", "payment.events", "PAID", "{\"paymentId\":99}", Map.of(), t0);
        repository.save(ReliableMessage.pending(envelope));

        AtomicBoolean failPublish = new AtomicBoolean(true);
        List<String> publishedIds = new ArrayList<>();
        List<String> deadLetterIds = new ArrayList<>();

        ReliableMessageDispatcher dispatcher = new ReliableMessageDispatcher(
                repository,
                msg -> {
                    if (failPublish.get()) {
                        throw new IllegalStateException("broker unreachable");
                    }
                    publishedIds.add(msg.messageId());
                },
                dead -> deadLetterIds.add(dead.message().messageId()),
                new FixedRetryBackoffStrategy(Duration.ofSeconds(30)),
                clock,
                2,
                Duration.ofMinutes(5));

        // 第 1 次派发失败 -> RETRYING (retryTimes = 1, nextRetryAt = t0 + 30s)
        assertThat(dispatcher.dispatchDueMessages(10)).isEqualTo(1);
        ReliableMessage afterFirst = repository.findByMessageId("msg-dlq-1").orElseThrow();
        assertThat(afterFirst.status()).isEqualTo(ReliableMessageStatus.RETRYING);
        assertThat(afterFirst.retryTimes()).isEqualTo(1);

        // 退避窗口未到期时不应被提前抢占
        clock.set(t0.plusSeconds(10));
        assertThat(dispatcher.dispatchDueMessages(10)).isZero();

        // 第 2 次重试失败 -> RETRYING (retryTimes = 2, nextRetryAt = t0 + 60s)
        clock.set(t0.plusSeconds(31));
        assertThat(dispatcher.dispatchDueMessages(10)).isEqualTo(1);
        assertThat(repository.findByMessageId("msg-dlq-1").orElseThrow().retryTimes()).isEqualTo(2);

        // 超过 maxRetryTimes=2 后再次失败 -> 进入 DEAD_LETTER 并触发处理器
        clock.set(t0.plusSeconds(65));
        assertThat(dispatcher.dispatchDueMessages(10)).isEqualTo(1);
        assertThat(repository.countByStatus(ReliableMessageStatus.DEAD_LETTER)).isEqualTo(1L);
        assertThat(deadLetterIds).containsExactly("msg-dlq-1");

        // 死信重放后恢复下游 Broker，消息应重新派发成功并置为 SENT
        assertThat(repository.replayDeadLetter("msg-dlq-1")).isTrue();
        ReliableMessage replayed = repository.findByMessageId("msg-dlq-1").orElseThrow();
        assertThat(replayed.status()).isEqualTo(ReliableMessageStatus.PENDING);
        assertThat(replayed.retryTimes()).isZero();

        failPublish.set(false);
        clock.set(Instant.now().plusSeconds(1));
        assertThat(dispatcher.dispatchDueMessages(10)).isEqualTo(1);
        assertThat(publishedIds).containsExactly("msg-dlq-1");
        assertThat(repository.findByMessageId("msg-dlq-1").orElseThrow().status())
                .isEqualTo(ReliableMessageStatus.SENT);
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> current;

        MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void set(Instant instant) {
            this.current.set(instant);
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
            return current.get();
        }
    }
}
