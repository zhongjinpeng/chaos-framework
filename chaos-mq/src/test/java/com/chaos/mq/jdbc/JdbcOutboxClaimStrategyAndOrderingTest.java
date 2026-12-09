package com.chaos.mq.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.reliable.ReliableMessage;
import com.chaos.mq.reliable.ReliableMessageStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * JDBC outbox 抢占方式选择（SKIP LOCKED / 条件 UPDATE）与同键严格顺序测试。
 */
class JdbcOutboxClaimStrategyAndOrderingTest {

    private static final Instant NOW = Instant.parse("2026-05-25T00:00:00Z");

    private EmbeddedDatabase database;

    private JdbcTemplate jdbcTemplate;

    /**
     * 初始化带 ordering_key 列的 H2 outbox 表。
     */
    @BeforeEach
    void setUp() {
        database = new EmbeddedDatabaseBuilder()
                .generateUniqueName(true)
                .setType(EmbeddedDatabaseType.H2)
                .build();
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-mq-outbox-schema-h2.sql")).execute(database);
        jdbcTemplate = new JdbcTemplate(database);
    }

    /**
     * 关闭数据库。
     */
    @AfterEach
    void tearDown() {
        database.shutdown();
    }

    /**
     * 候选 SQL：只有 SKIP LOCKED 模式追加行锁子句，只有启用顺序时追加同键前序消息排除条件。
     */
    @Test
    void claimSqlShouldMatchStrategyAndOrdering() {
        String plain = JdbcOutboxMessageRepository.claimCandidateSql("t", true, false, false);
        assertThat(plain).doesNotContainIgnoringCase("for update").doesNotContain("ordering_key");

        String skipLocked = JdbcOutboxMessageRepository.claimCandidateSql("t", true, false, true);
        assertThat(skipLocked).endsWith("for update skip locked");

        String ordered = JdbcOutboxMessageRepository.claimCandidateSql("t", false, true, false);
        assertThat(ordered).contains("not exists").contains("p.id < o.id").contains("p.status in (?, ?, ?)")
                .doesNotContainIgnoringCase("for update");
    }

    /**
     * 只有 MySQL 8+、MariaDB 10.6+、PostgreSQL 9.5+ 被识别为支持 SKIP LOCKED。
     */
    @Test
    void shouldDetectSkipLockedSupportByProductAndVersion() {
        assertThat(OutboxClaimStrategy.supportsSkipLocked("MySQL", 8, 0)).isTrue();
        assertThat(OutboxClaimStrategy.supportsSkipLocked("MySQL", 5, 7)).isFalse();
        assertThat(OutboxClaimStrategy.supportsSkipLocked("MariaDB", 10, 6)).isTrue();
        assertThat(OutboxClaimStrategy.supportsSkipLocked("MariaDB", 10, 5)).isFalse();
        assertThat(OutboxClaimStrategy.supportsSkipLocked("PostgreSQL", 9, 5)).isTrue();
        assertThat(OutboxClaimStrategy.supportsSkipLocked("PostgreSQL", 9, 4)).isFalse();
        assertThat(OutboxClaimStrategy.supportsSkipLocked("PostgreSQL", 16, 1)).isTrue();
        assertThat(OutboxClaimStrategy.supportsSkipLocked("H2", 2, 3)).isFalse();
        assertThat(OutboxClaimStrategy.supportsSkipLocked(null, 0, 0)).isFalse();
    }

    /**
     * AUTO 只在 PostgreSQL 上选择 SKIP LOCKED：MySQL / MariaDB 的抢占查询无法按索引顺序读取，会锁住所有匹配行。
     */
    @Test
    void autoShouldSelectSkipLockedOnlyOnPostgreSql() {
        assertThat(OutboxClaimStrategy.autoSelectsSkipLocked("PostgreSQL", 16, 1)).isTrue();
        assertThat(OutboxClaimStrategy.autoSelectsSkipLocked("PostgreSQL", 9, 4)).isFalse();
        assertThat(OutboxClaimStrategy.autoSelectsSkipLocked("MySQL", 8, 4)).isFalse();
        assertThat(OutboxClaimStrategy.autoSelectsSkipLocked("MariaDB", 11, 4)).isFalse();
        assertThat(OutboxClaimStrategy.autoSelectsSkipLocked("H2", 2, 3)).isFalse();
        assertThat(OutboxClaimStrategy.autoSelectsSkipLocked(null, 0, 0)).isFalse();
    }

    /**
     * AUTO：没有事务模板或数据库不支持时回退条件 UPDATE；CONDITIONAL_UPDATE 始终不用 SKIP LOCKED；
     * 强制 SKIP_LOCKED 但没有事务模板时给出诊断异常。
     */
    @Test
    void shouldResolveClaimStrategy() {
        assertThat(repository(null, OutboxClaimStrategy.AUTO, true).useSkipLocked()).isFalse();
        assertThat(repository(transactions(), OutboxClaimStrategy.AUTO, true).useSkipLocked()).isFalse();
        assertThat(repository(transactions(), OutboxClaimStrategy.CONDITIONAL_UPDATE, true).useSkipLocked()).isFalse();
        assertThat(repository(transactions(), OutboxClaimStrategy.SKIP_LOCKED, true).useSkipLocked()).isTrue();
        assertThatThrownBy(() -> repository(null, OutboxClaimStrategy.SKIP_LOCKED, true))
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("chaos.mq.outbox.claim-strategy");
    }

    /**
     * SKIP LOCKED 路径：候选查询与状态更新在同一事务内执行，抢占结果与条件 UPDATE 一致，不会重复抢占。
     */
    @Test
    void skipLockedClaimShouldRunInsideTransaction() {
        JdbcOutboxMessageRepository repository = repository(transactions(), OutboxClaimStrategy.SKIP_LOCKED, true);
        for (int i = 1; i <= 3; i++) {
            repository.save(ReliableMessage.pending(envelope("lock-" + i, null, i)));
        }

        List<ReliableMessage> first = repository.claimDueMessages(NOW, 2, NOW.minusSeconds(60));
        List<ReliableMessage> second = repository.claimDueMessages(NOW, 2, NOW.minusSeconds(60));

        assertThat(first).extracting(message -> message.message().messageId()).containsExactly("lock-1", "lock-2");
        assertThat(second).extracting(message -> message.message().messageId()).containsExactly("lock-3");
        assertThat(repository.countByStatus(ReliableMessageStatus.SENDING)).isEqualTo(3L);
    }

    /**
     * 同键严格顺序：同一顺序键下更早的消息未结束（PENDING / RETRYING / SENDING）时，后面的消息不会被抢占；
     * 不同键、无键消息不受影响；更早的消息进入死信后放行后续消息。
     */
    @Test
    void shouldHoldBackLaterMessagesWithSameOrderingKey() {
        JdbcOutboxMessageRepository repository = repository(null, OutboxClaimStrategy.AUTO, true);
        repository.save(ReliableMessage.pending(envelope("a-1", "order-A", 1)));
        repository.save(ReliableMessage.pending(envelope("a-2", "order-A", 2)));
        repository.save(ReliableMessage.pending(envelope("b-1", "order-B", 3)));
        repository.save(ReliableMessage.pending(envelope("n-1", null, 4)));
        assertThat(jdbcTemplate.queryForObject(
                "select ordering_key from chaos_mq_outbox where message_id = 'a-2'", String.class))
                .isEqualTo("order-A");

        List<ReliableMessage> first = repository.claimDueMessages(NOW, 10, NOW.minusSeconds(60));
        assertThat(first).extracting(message -> message.message().messageId())
                .containsExactlyInAnyOrder("a-1", "b-1", "n-1");

        // a-1 发送失败进入 RETRYING：即使 a-1 还没到重试时间，a-2 也必须继续等待
        ReliableMessage a1 = first.stream().filter(m -> m.message().messageId().equals("a-1")).findFirst().orElseThrow();
        assertThat(repository.completeClaim(a1.retrying(NOW.plusSeconds(30), "broker down"))).isTrue();
        assertThat(repository.claimDueMessages(NOW.plusSeconds(1), 10, NOW.minusSeconds(60))).isEmpty();

        // a-1 重试后进入死信：不再阻塞同键后续消息
        List<ReliableMessage> retried = repository.claimDueMessages(NOW.plusSeconds(31), 10, NOW.minusSeconds(60));
        assertThat(retried).extracting(message -> message.message().messageId()).containsExactly("a-1");
        assertThat(repository.completeClaim(retried.get(0).deadLetter("still down"))).isTrue();
        assertThat(repository.claimDueMessages(NOW.plusSeconds(32), 10, NOW.minusSeconds(60)))
                .extracting(message -> message.message().messageId())
                .containsExactly("a-2");
    }

    /**
     * 关闭开关或表中没有 ordering_key 列时保持旧行为：同键消息可以同时被抢占。
     */
    @Test
    void shouldKeepLegacyBehaviourWithoutOrderingColumnOrWhenDisabled() {
        JdbcOutboxMessageRepository disabled = repository(null, OutboxClaimStrategy.AUTO, false);
        disabled.save(ReliableMessage.pending(envelope("a-1", "order-A", 1)));
        disabled.save(ReliableMessage.pending(envelope("a-2", "order-A", 2)));
        assertThat(disabled.claimDueMessages(NOW, 10, NOW.minusSeconds(60))).hasSize(2);

        jdbcTemplate.execute("drop index idx_chaos_mq_outbox_ordering");
        jdbcTemplate.execute("alter table chaos_mq_outbox drop column ordering_key");
        JdbcOutboxMessageRepository withoutColumn = repository(null, OutboxClaimStrategy.AUTO, true);
        withoutColumn.save(ReliableMessage.pending(envelope("c-1", "order-C", 3)));
        withoutColumn.save(ReliableMessage.pending(envelope("c-2", "order-C", 4)));
        assertThat(withoutColumn.claimDueMessages(NOW, 10, NOW.minusSeconds(60)))
                .extracting(message -> message.message().messageId())
                .containsExactly("c-1", "c-2");
        assertThat(OutboxSchemaVerifier.verify(jdbcTemplate, "chaos_mq_outbox")).isEmpty();
    }

    /**
     * 空白顺序键视为无键，超长顺序键截断到列长度。
     */
    @Test
    void shouldNormalizeOrderingKey() {
        assertThat(JdbcOutboxMessageRepository.orderingKey(Map.of(MessageHeaders.ORDERING_KEY, " "))).isNull();
        assertThat(JdbcOutboxMessageRepository.orderingKey(Map.of())).isNull();
        assertThat(JdbcOutboxMessageRepository.orderingKey(Map.of(MessageHeaders.ORDERING_KEY, "x".repeat(300))))
                .hasSize(JdbcOutboxMessageRepository.ORDERING_KEY_MAX_LENGTH);
    }

    private JdbcOutboxMessageRepository repository(TransactionTemplate transactions, OutboxClaimStrategy strategy,
                                                   boolean strictOrdering) {
        return new JdbcOutboxMessageRepository(jdbcTemplate, new ObjectMapper(), "chaos_mq_outbox",
                transactions, strategy, strictOrdering);
    }

    private TransactionTemplate transactions() {
        TransactionTemplate template = new TransactionTemplate(new DataSourceTransactionManager(database));
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    private static MessageEnvelope<String> envelope(String messageId, String orderingKey, int sequence) {
        Map<String, String> headers = orderingKey == null ? Map.of() : Map.of(MessageHeaders.ORDERING_KEY, orderingKey);
        return new MessageEnvelope<>(messageId, "order.created", "created", "payload-" + messageId, headers,
                NOW.minusSeconds(100 - sequence));
    }
}
