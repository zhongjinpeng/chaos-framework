package com.chaos.mq.reliable.actuate;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.jdbc.JdbcOutboxMessageRepository;
import com.chaos.mq.reliable.ReliableMessage;
import com.chaos.mq.reliable.ReliableMessageStatus;
import tools.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * Outbox Actuator 运维端点测试。
 */
class OutboxOpsEndpointTest {

    private static final Instant NOW = Instant.parse("2026-05-26T10:00:00Z");

    private EmbeddedDatabase database;

    private JdbcOutboxMessageRepository repository;

    private OutboxOpsEndpoint endpoint;

    @BeforeEach
    void setUp() {
        database = new EmbeddedDatabaseBuilder()
                .generateUniqueName(true)
                .setType(EmbeddedDatabaseType.H2)
                .build();
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-mq-outbox-schema-h2.sql")).execute(database);
        repository = new JdbcOutboxMessageRepository(new JdbcTemplate(database), new ObjectMapper(), "chaos_mq_outbox");
        endpoint = new OutboxOpsEndpoint(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown() {
        database.shutdown();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldInspectReplayAndPurgeDeadLetters() {
        repository.save(new ReliableMessage(
                new MessageEnvelope<>("dlq-old", "order.events", "created", "p1", Map.of(), NOW.minus(Duration.ofDays(10))),
                ReliableMessageStatus.DEAD_LETTER,
                5,
                NOW.minus(Duration.ofDays(10)),
                "timeout",
                NOW.minus(Duration.ofDays(10)),
                NOW.minus(Duration.ofDays(10))));
        repository.save(new ReliableMessage(
                new MessageEnvelope<>("dlq-recent", "order.events", "created", "p2", Map.of(), NOW.minusSeconds(60)),
                ReliableMessageStatus.DEAD_LETTER,
                3,
                NOW.minusSeconds(60),
                "timeout",
                NOW.minusSeconds(60),
                NOW.minusSeconds(60)));

        Map<String, Object> inspected = endpoint.inspect(null, 0, 10);
        assertThat(inspected.get("status")).isEqualTo("DEAD_LETTER");
        List<Map<String, Object>> items = (List<Map<String, Object>>) inspected.get("items");
        assertThat(items).hasSize(2);

        Map<String, Object> purged = endpoint.purgeDeadLetters(Duration.ofDays(7), 100);
        assertThat(purged).containsEntry("deleted", 1);
        assertThat(repository.findByMessageId("dlq-old")).isEmpty();

        Map<String, Object> replayed = endpoint.replayDeadLetters("dlq-recent", null);
        assertThat(replayed).containsEntry("mode", "single").containsEntry("replayed", 1);
        assertThat(repository.findByMessageId("dlq-recent").orElseThrow().status())
                .isEqualTo(ReliableMessageStatus.PENDING);
    }

    /**
     * 保留期低于最小保留期（默认 1 小时）时拒绝清理，死信保持不动；最小保留期可显式调低。
     */
    @Test
    void shouldRejectPurgeBelowMinimumRetention() {
        repository.save(new ReliableMessage(
                new MessageEnvelope<>("dlq-keep", "order.events", "", "p1", Map.of(), NOW.minusSeconds(60)),
                ReliableMessageStatus.DEAD_LETTER,
                3,
                NOW.minusSeconds(60),
                "err",
                NOW.minusSeconds(60),
                NOW.minusSeconds(60)));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> endpoint.purgeDeadLetters(Duration.ZERO, 100))
                .isInstanceOf(org.springframework.boot.actuate.endpoint.InvalidEndpointRequestException.class)
                .hasMessageContaining("minimum retention");
        assertThat(repository.findByMessageId("dlq-keep")).isPresent();

        OutboxOpsEndpoint relaxed = new OutboxOpsEndpoint(
                repository, java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC), Duration.ZERO);
        assertThat(relaxed.purgeDeadLetters(Duration.ZERO, 100)).containsEntry("deleted", 1);
    }

    /**
     * 清理请求无论被拒绝还是执行，都要送到运维审计出口；审计出口抛异常不影响操作本身。
     */
    @Test
    void shouldRecordOpsAuditForRejectedAndAcceptedPurge() {
        java.util.List<com.chaos.core.ops.OpsAuditEvent> events = new java.util.ArrayList<>();
        endpoint.setOpsAuditRecorder(events::add);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> endpoint.purgeDeadLetters(Duration.ZERO, 100))
                .isInstanceOf(org.springframework.boot.actuate.endpoint.InvalidEndpointRequestException.class);
        endpoint.purgeDeadLetters(Duration.ofDays(30), 100);

        assertThat(events).hasSize(2);
        assertThat(events.get(0).action()).isEqualTo("purge");
        assertThat(events.get(0).accepted()).isFalse();
        assertThat(events.get(1).accepted()).isTrue();
        assertThat(events.get(1).details()).containsKey("deleted");

        endpoint.setOpsAuditRecorder(event -> {
            throw new IllegalStateException("audit sink down");
        });
        assertThat(endpoint.purgeDeadLetters(Duration.ofDays(30), 100)).containsEntry("deleted", 0);
    }

    @Test
    void shouldSupportBatchReplay() {
        repository.save(new ReliableMessage(
                new MessageEnvelope<>("dlq-b1", "order.events", "", "p1", Map.of(), NOW),
                ReliableMessageStatus.DEAD_LETTER,
                3,
                NOW,
                "err",
                NOW,
                NOW));

        Map<String, Object> batchResult = endpoint.replayDeadLetters(null, 50);
        assertThat(batchResult).containsEntry("mode", "batch").containsEntry("replayed", 1);
    }
}
