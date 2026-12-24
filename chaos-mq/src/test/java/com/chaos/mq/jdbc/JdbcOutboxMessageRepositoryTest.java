package com.chaos.mq.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tools.jackson.databind.ObjectMapper;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.MessagePublisher;
import com.chaos.mq.RawJsonPayload;
import com.chaos.mq.reliable.FixedRetryBackoffStrategy;
import com.chaos.mq.reliable.ReliableMessage;
import com.chaos.mq.reliable.ReliableMessageDispatcher;
import com.chaos.mq.reliable.ReliableMessageStatus;
import com.chaos.mq.reliable.UnreadablePayload;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * JDBC outbox 仓储测试。
 */
class JdbcOutboxMessageRepositoryTest {

    private EmbeddedDatabase database;

    private JdbcOutboxMessageRepository repository;

    /**
     * 初始化 H2 数据库和 outbox 表。
     */
    @BeforeEach
    void setUp() {
        database = new EmbeddedDatabaseBuilder()
                .generateUniqueName(true)
                .setType(EmbeddedDatabaseType.H2)
                .build();
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-mq-outbox-schema.sql")).execute(database);
        repository = new JdbcOutboxMessageRepository(new JdbcTemplate(database), new ObjectMapper(), "chaos_mq_outbox");
    }

    /**
     * 保存后应能按消息 ID 查询并还原消息字段。
     */
    @Test
    void shouldSaveAndFindMessage() {
        ReliableMessage message = ReliableMessage.pending(envelope("msg-1"));

        repository.save(message);

        ReliableMessage saved = repository.findByMessageId("msg-1").orElseThrow();
        assertThat(saved.message().messageId()).isEqualTo("msg-1");
        assertThat(saved.message().topic()).isEqualTo("order.created");
        assertThat(saved.message().headers()).containsEntry("X-Trace-Id", "trace-1");
        assertThat(saved.status()).isEqualTo(ReliableMessageStatus.PENDING);
    }

    /**
     * 到期查询只返回待发送或待重试消息。
     */
    @Test
    void shouldFindDueMessagesOnly() {
        repository.save(ReliableMessage.pending(envelope("msg-2")));
        repository.save(ReliableMessage.pending(envelope("msg-3"))
                .retrying(Instant.parse("2026-05-25T01:00:00Z"), "broker unavailable"));

        assertThat(repository.findDueMessages(Instant.parse("2026-05-25T00:00:00Z"), 10))
                .extracting(message -> message.message().messageId())
                .containsExactly("msg-2");
        assertThat(repository.findDueMessages(Instant.parse("2026-05-25T02:00:00Z"), 10))
                .extracting(message -> message.message().messageId())
                .containsExactly("msg-2", "msg-3");
    }

    /**
     * 更新状态后应持久化重试次数、下一次重试时间和错误信息。
     */
    @Test
    void shouldUpdateMessageStatus() {
        repository.save(ReliableMessage.pending(envelope("msg-4")));
        ReliableMessage retrying = repository.findByMessageId("msg-4").orElseThrow()
                .retrying(Instant.parse("2026-05-25T01:00:00Z"), "broker unavailable");

        repository.update(retrying);

        ReliableMessage saved = repository.findByMessageId("msg-4").orElseThrow();
        assertThat(saved.status()).isEqualTo(ReliableMessageStatus.RETRYING);
        assertThat(saved.retryTimes()).isEqualTo(1);
        assertThat(saved.nextRetryAt()).isEqualTo(Instant.parse("2026-05-25T01:00:00Z"));
        assertThat(saved.lastError()).isEqualTo("broker unavailable");
    }

    /**
     * 多实例同时抢占：其他实例在本实例查询候选之后抢走了前几条，本实例应继续抢占候选窗口中后面的消息，
     * 而不是只抢到 0 条就结束本轮。
     */
    @Test
    void shouldContinuePastRowsClaimedConcurrentlyByOtherInstance() {
        Instant now = Instant.parse("2026-05-25T00:00:00Z");
        for (int i = 1; i <= 9; i++) {
            repository.save(ReliableMessage.pending(new MessageEnvelope<>("race-" + i, "order.created", "created",
                    "payload", Map.of(), now.minusSeconds(100 - i))));
        }
        JdbcOutboxMessageRepository other = repository;
        List<String> otherClaimed = new java.util.ArrayList<>();
        JdbcTemplate racingTemplate = new JdbcTemplate(database) {
            @Override
            public <T> List<T> query(String sql, org.springframework.jdbc.core.RowMapper<T> rowMapper, Object... args) {
                List<T> rows = super.query(sql, rowMapper, args);
                if (otherClaimed.isEmpty()) {
                    // 候选已查出、尚未更新时，另一个实例抢走了同一批消息
                    other.claimDueMessages(now, 3, now.minusSeconds(60))
                            .forEach(message -> otherClaimed.add(message.message().messageId()));
                }
                return rows;
            }
        };
        JdbcOutboxMessageRepository racing =
                new JdbcOutboxMessageRepository(racingTemplate, new ObjectMapper(), "chaos_mq_outbox");

        List<ReliableMessage> claimed = racing.claimDueMessages(now, 3, now.minusSeconds(60));

        assertThat(otherClaimed).containsExactly("race-1", "race-2", "race-3");
        assertThat(claimed).extracting(message -> message.message().messageId())
                .containsExactly("race-4", "race-5", "race-6");
        assertThat(repository.countByStatus(ReliableMessageStatus.SENDING)).isEqualTo(6L);
    }

    /**
     * 已被一个仓储实例抢占的消息，另一个实例不应再次抢占。
     */
    @Test
    void shouldClaimDueMessagesOnlyOnceAcrossInstances() {
        repository.save(ReliableMessage.pending(envelope("msg-5")));
        JdbcOutboxMessageRepository anotherRepository =
                new JdbcOutboxMessageRepository(new JdbcTemplate(database), new ObjectMapper(), "chaos_mq_outbox");

        assertThat(repository.claimDueMessages(Instant.parse("2026-05-25T00:00:00Z"), 10))
                .extracting(message -> message.message().messageId())
                .containsExactly("msg-5");
        assertThat(anotherRepository.claimDueMessages(Instant.parse("2026-05-25T00:00:00Z"), 10))
                .isEmpty();
        assertThat(repository.findByMessageId("msg-5")).get()
                .extracting(ReliableMessage::status)
                .isEqualTo(ReliableMessageStatus.SENDING);
    }

    /**
     * 发送中超过 claim 超时时间的消息应允许重新抢占。
     */
    @Test
    void shouldReclaimSendingMessagesAfterClaimTimeout() {
        repository.save(ReliableMessage.pending(envelope("msg-6")));
        Instant firstClaimAt = Instant.parse("2026-05-25T00:00:00Z");
        repository.claimDueMessages(firstClaimAt, 10);
        JdbcOutboxMessageRepository anotherRepository =
                new JdbcOutboxMessageRepository(new JdbcTemplate(database), new ObjectMapper(), "chaos_mq_outbox");

        assertThat(anotherRepository.claimDueMessages(
                Instant.parse("2026-05-25T00:01:00Z"),
                10,
                Instant.parse("2026-05-24T23:59:59Z")
        )).isEmpty();

        assertThat(anotherRepository.claimDueMessages(
                Instant.parse("2026-05-25T00:06:00Z"),
                10,
                Instant.parse("2026-05-25T00:01:00Z")
        )).extracting(message -> message.message().messageId())
                .containsExactly("msg-6");
    }

    /**
     * 回收发送超时消息时应累加重试次数。
     */
    @Test
    void shouldIncreaseRetryTimesWhenReclaimingSendingMessage() {
        repository.save(ReliableMessage.pending(envelope("msg-7")));
        repository.claimDueMessages(Instant.parse("2026-05-25T00:00:00Z"), 10);
        JdbcOutboxMessageRepository anotherRepository =
                new JdbcOutboxMessageRepository(new JdbcTemplate(database), new ObjectMapper(), "chaos_mq_outbox");

        assertThat(anotherRepository.claimDueMessages(
                Instant.parse("2026-05-25T00:06:00Z"), 10, Instant.parse("2026-05-25T00:01:00Z")))
                .singleElement()
                .extracting(ReliableMessage::retryTimes)
                .isEqualTo(1);
        assertThat(repository.findByMessageId("msg-7")).get()
                .extracting(ReliableMessage::retryTimes)
                .isEqualTo(1);
    }

    /**
     * claim 被其他实例接管后，原实例迟到的结果不能覆盖状态。
     */
    @Test
    void shouldRejectCompletionFromInstanceThatLostClaim() {
        repository.save(ReliableMessage.pending(envelope("msg-8")));
        ReliableMessage firstClaim = repository.claimDueMessages(Instant.parse("2026-05-25T00:00:00Z"), 10).getFirst();
        JdbcOutboxMessageRepository anotherRepository =
                new JdbcOutboxMessageRepository(new JdbcTemplate(database), new ObjectMapper(), "chaos_mq_outbox");
        ReliableMessage secondClaim = anotherRepository.claimDueMessages(
                Instant.parse("2026-05-25T00:06:00Z"), 10, Instant.parse("2026-05-25T00:01:00Z")).getFirst();

        assertThat(anotherRepository.completeClaim(secondClaim.sent())).isTrue();
        assertThat(repository.completeClaim(firstClaim.retrying(Instant.parse("2026-05-25T01:00:00Z"), "late failure")))
                .isFalse();
        assertThat(repository.findByMessageId("msg-8")).get()
                .extracting(ReliableMessage::status)
                .isEqualTo(ReliableMessageStatus.SENT);
    }

    /**
     * 超长错误信息应能写入 varchar(1024) 字段。
     */
    @Test
    void shouldPersistTruncatedLastError() {
        repository.save(ReliableMessage.pending(envelope("msg-9")));
        ReliableMessage claimed = repository.claimDueMessages(Instant.parse("2026-05-25T00:00:00Z"), 10).getFirst();

        assertThat(repository.completeClaim(claimed.retrying(Instant.parse("2026-05-25T01:00:00Z"), "e".repeat(4000))))
                .isTrue();
        assertThat(repository.findByMessageId("msg-9").orElseThrow().lastError())
                .hasSize(ReliableMessage.MAX_LAST_ERROR_LENGTH);
    }

    /**
     * 只清理保留期之前的 SENT 消息。
     */
    @Test
    void shouldDeleteOnlyExpiredSentMessages() {
        repository.save(ReliableMessage.pending(envelope("msg-10")));
        repository.save(ReliableMessage.pending(envelope("msg-11")));
        ReliableMessage claimed = repository.claimDueMessages(Instant.parse("2026-05-25T00:00:00Z"), 1).getFirst();
        repository.completeClaim(claimed.sent());

        assertThat(repository.deleteSentMessagesBefore(Instant.now().minusSeconds(3600), 100)).isZero();
        assertThat(repository.deleteSentMessagesBefore(Instant.now().plusSeconds(60), 100)).isEqualTo(1);
        assertThat(repository.findByMessageId(claimed.message().messageId())).isEmpty();
        assertThat(repository.findByMessageId("msg-10").isPresent() || repository.findByMessageId("msg-11").isPresent())
                .isTrue();
    }

    /**
     * 批量清理应支持多条与跨批次（超过 500 条）SENT 记录。
     */
    @Test
    void shouldDeleteExpiredSentMessagesInBatches() {
        for (int i = 0; i < 505; i++) {
            repository.save(ReliableMessage.pending(envelope("batch-" + i)));
        }
        for (ReliableMessage claimed : repository.claimDueMessages(Instant.parse("2026-05-25T00:00:00Z"), 600)) {
            repository.completeClaim(claimed.sent());
        }

        int deleted = repository.deleteSentMessagesBefore(Instant.now().plusSeconds(60), 600);
        assertThat(deleted).isEqualTo(505);
        assertThat(repository.findByMessageId("batch-0")).isEmpty();
        assertThat(repository.findByMessageId("batch-504")).isEmpty();
    }

    /**
     * 查询不存在的消息返回空，基础设施异常必须抛出。
     */
    @Test
    void shouldReturnEmptyOnlyWhenMessageMissing() {
        assertThat(repository.findByMessageId("missing")).isEmpty();
        database.shutdown();
        assertThatThrownBy(() -> repository.findByMessageId("missing"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    /**
     * 非法表名应在构造时拒绝。
     */
    @Test
    void shouldRejectIllegalTableName() {
        assertThatThrownBy(() -> new JdbcOutboxMessageRepository(
                new JdbcTemplate(database), new ObjectMapper(), "chaos_mq_outbox; drop table x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 强类型业务载荷入库时应记录 PAYLOAD_TYPE，出库时还原为原始类型；类不可加载时原样透传 JSON，原始 String 保留字符串。
     */
    @Test
    void shouldRestoreTypedPayloadAndPassThroughRawJsonWhenClassMissingOrString() throws Exception {
        OrderPayload typedPayload = new OrderPayload(
                "ORD-100", new BigDecimal("299.50"), Instant.parse("2026-05-25T08:30:00Z"));
        repository.save(ReliableMessage.pending(new MessageEnvelope<>(
                "typed-1", "order.created", "created", typedPayload, Map.of("X-Trace-Id", "t-1"),
                Instant.parse("2026-05-25T08:30:00Z"))));

        ReliableMessage restored = repository.findByMessageId("typed-1").orElseThrow();
        assertThat(restored.message().headers())
                .containsEntry(MessageHeaders.PAYLOAD_TYPE, OrderPayload.class.getName());
        assertThat(restored.message().payload()).isEqualTo(typedPayload);

        repository.save(ReliableMessage.pending(new MessageEnvelope<>(
                "unknown-type-1", "order.created", "created", Map.of("orderNo", "ORD-200", "amount", 12.5), Map.of(),
                Instant.parse("2026-05-25T08:30:00Z"))));
        // 模拟滚动发布：写入方的载荷类在出库实例上不存在
        new JdbcTemplate(database).update("update chaos_mq_outbox set headers_json = ? where message_id = ?",
                "{\"" + MessageHeaders.PAYLOAD_TYPE + "\":\"com.chaos.nonexistent.DeletedPayload\"}",
                "unknown-type-1");
        String storedJson = new JdbcTemplate(database).queryForObject(
                "select payload_json from chaos_mq_outbox where message_id = ?", String.class, "unknown-type-1");
        ReliableMessage unknownRestored = repository.findByMessageId("unknown-type-1").orElseThrow();
        assertThat(unknownRestored.message().payload()).isEqualTo(new RawJsonPayload(storedJson));
        // JSON 序列化器（Kafka JacksonJsonSerializer / Jackson 消息转换器）必须原样输出，不能再编码成 JSON 字符串
        assertThat(new ObjectMapper().writeValueAsString(unknownRestored.message().payload())).isEqualTo(storedJson);
        try (var serializer = new org.springframework.kafka.support.serializer.JacksonJsonSerializer<Object>()) {
            assertThat(new String(serializer.serialize("order.created", unknownRestored.message().payload()),
                    java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(storedJson);
        }

        repository.save(ReliableMessage.pending(new MessageEnvelope<>(
                "str-1", "order.created", "created", "{\"raw\":true}", Map.of(),
                Instant.parse("2026-05-25T08:30:00Z"))));
        ReliableMessage stringRestored = repository.findByMessageId("str-1").orElseThrow();
        assertThat(stringRestored.message().headers()).doesNotContainKey(MessageHeaders.PAYLOAD_TYPE);
        assertThat(stringRestored.message().payload()).isEqualTo("{\"raw\":true}");
    }

    /**
     * 配置受信包后，只有受信包和 JDK 值类型按类型头还原；其余类型不实例化，原样透传 JSON。
     */
    @Test
    void shouldOnlyDeserializePayloadTypesInTrustedPackages() {
        OrderPayload payload = new OrderPayload("ORD-400", new BigDecimal("2.00"), Instant.parse("2026-05-25T08:30:00Z"));
        repository.save(ReliableMessage.pending(new MessageEnvelope<>(
                "trusted-1", "order.created", "created", payload, Map.of(), Instant.parse("2026-05-25T08:30:00Z"))));
        repository.save(ReliableMessage.pending(envelope("trusted-map-1")));
        String storedJson = new JdbcTemplate(database).queryForObject(
                "select payload_json from chaos_mq_outbox where message_id = ?", String.class, "trusted-1");

        repository.setTrustedPayloadPackages(List.of("com.chaos.mq"));
        assertThat(repository.findByMessageId("trusted-1").orElseThrow().message().payload()).isEqualTo(payload);
        assertThat(repository.findByMessageId("trusted-map-1").orElseThrow().message().payload())
                .isInstanceOf(Map.class);

        // 前缀按包边界匹配：com.chaos.m 不能放行 com.chaos.mq 下的类
        repository.setTrustedPayloadPackages(List.of("com.acme.order", "com.chaos.m"));
        assertThat(repository.findByMessageId("trusted-1").orElseThrow().message().payload())
                .isEqualTo(new RawJsonPayload(storedJson));
        assertThat(repository.findByMessageId("trusted-map-1").orElseThrow().message().payload())
                .isInstanceOf(Map.class);

        repository.setTrustedPayloadPackages(List.of());
        assertThat(repository.findByMessageId("trusted-1").orElseThrow().message().payload()).isEqualTo(payload);
    }

    /**
     * PAYLOAD_TYPE 必须取自真实载荷类型：调用方透传的同名头（例如从消费到的消息复制）不能决定出库反序列化类型。
     */
    @Test
    void shouldAlwaysRecordActualPayloadTypeIgnoringCallerHeader() {
        OrderPayload payload = new OrderPayload("ORD-300", new BigDecimal("1.00"), Instant.parse("2026-05-25T08:30:00Z"));
        repository.save(ReliableMessage.pending(new MessageEnvelope<>(
                "spoofed-1", "order.created", "created", payload,
                Map.of(MessageHeaders.PAYLOAD_TYPE, "java.util.HashMap"), Instant.parse("2026-05-25T08:30:00Z"))));
        repository.save(ReliableMessage.pending(new MessageEnvelope<>(
                "spoofed-2", "order.created", "created", "plain text",
                Map.of(MessageHeaders.PAYLOAD_TYPE, OrderPayload.class.getName()),
                Instant.parse("2026-05-25T08:30:00Z"))));

        ReliableMessage typed = repository.findByMessageId("spoofed-1").orElseThrow();
        assertThat(typed.message().headers()).containsEntry(MessageHeaders.PAYLOAD_TYPE, OrderPayload.class.getName());
        assertThat(typed.message().payload()).isEqualTo(payload);
        ReliableMessage text = repository.findByMessageId("spoofed-2").orElseThrow();
        assertThat(text.message().headers()).doesNotContainKey(MessageHeaders.PAYLOAD_TYPE);
        assertThat(text.message().payload()).isEqualTo("plain text");
    }

    /**
     * 载荷类可加载但 JSON 不兼容（滚动发布期间新旧版本字段不一致）时，不能直接进死信，也不能阻塞抢占：
     * 该行照常被抢占但不发送，按失败退避重试（next_retry_at 后移，移出候选窗口），超过最大重试次数后才经
     * 死信处理器进入死信。
     */
    @Test
    void shouldRetryUndeserializableRowWithBackoffThenDeadLetterThroughHandler() {
        Instant now = Instant.parse("2026-05-25T09:00:00Z");
        repository.save(ReliableMessage.pending(new MessageEnvelope<>(
                "poison-1", "order.created", "created",
                new OrderPayload("ORD-1", new BigDecimal("1.00"), Instant.parse("2026-05-25T08:00:00Z")),
                Map.of(), Instant.parse("2026-05-25T08:00:00Z"))));
        new JdbcTemplate(database).update(
                "update chaos_mq_outbox set payload_json = ? where message_id = ?",
                "{\"orderNo\":\"ORD-1\",\"amount\":\"not-a-number\"}", "poison-1");
        repository.save(ReliableMessage.pending(new MessageEnvelope<>(
                "healthy-1", "order.created", "created", Map.of("orderNo", "ORD-2"), Map.of(),
                Instant.parse("2026-05-25T08:30:00Z"))));
        List<String> published = new ArrayList<>();
        List<ReliableMessage> deadLetters = new ArrayList<>();
        MessagePublisher publisher = message -> published.add(message.messageId());

        int dispatched = dispatcher(publisher, deadLetters, now).dispatchDueMessages(10);

        assertThat(dispatched).isEqualTo(2);
        assertThat(published).containsExactly("healthy-1");
        assertThat(status("poison-1")).isEqualTo(ReliableMessageStatus.RETRYING.name());
        assertThat(new JdbcTemplate(database).queryForObject(
                "select retry_times from chaos_mq_outbox where message_id = ?", Integer.class, "poison-1"))
                .isEqualTo(1);
        assertThat(new JdbcTemplate(database).queryForObject(
                "select last_error from chaos_mq_outbox where message_id = ?", String.class, "poison-1"))
                .contains("deserialize");
        // 退避期内不再出现在候选窗口中
        assertThat(repository.claimDueMessages(now, 10, now.minusSeconds(60))).isEmpty();
        assertThat(deadLetters).isEmpty();

        dispatcher(publisher, deadLetters, now.plusSeconds(10)).dispatchDueMessages(10);

        assertThat(published).containsExactly("healthy-1");
        assertThat(status("poison-1")).isEqualTo(ReliableMessageStatus.DEAD_LETTER.name());
        assertThat(deadLetters).singleElement().satisfies(message -> {
            assertThat(message.message().messageId()).isEqualTo("poison-1");
            assertThat(message.message().payload()).isInstanceOf(UnreadablePayload.class);
            assertThat(message.lastError()).contains("deserialize");
        });
        // 原始载荷不被修改，修复后可重放
        assertThat(new JdbcTemplate(database).queryForObject(
                "select payload_json from chaos_mq_outbox where message_id = ?", String.class, "poison-1"))
                .contains("not-a-number");
    }

    private ReliableMessageDispatcher dispatcher(MessagePublisher publisher, List<ReliableMessage> deadLetters,
                                                 Instant now) {
        return new ReliableMessageDispatcher(repository, publisher, deadLetters::add,
                new FixedRetryBackoffStrategy(Duration.ofSeconds(5)), Clock.fixed(now, ZoneOffset.UTC), 1);
    }

    private String status(String messageId) {
        return new JdbcTemplate(database).queryForObject(
                "select status from chaos_mq_outbox where message_id = ?", String.class, messageId);
    }

    /**
     * 死信消息应支持按状态分页查询、单条重放、批量重放与过期清理。
     */
    @Test
    void shouldQueryReplayAndDeleteDeadLetterMessages() {
        Instant baseTime = Instant.parse("2026-05-25T00:00:00Z");
        for (int i = 1; i <= 3; i++) {
            repository.save(new ReliableMessage(
                    envelope("dlq-" + i),
                    ReliableMessageStatus.DEAD_LETTER,
                    5,
                    baseTime,
                    "broker timeout",
                    baseTime,
                    baseTime.plusSeconds(i * 60L)));
        }

        List<ReliableMessage> page = repository.findByStatus(ReliableMessageStatus.DEAD_LETTER, 0, 2);
        assertThat(page).extracting(m -> m.message().messageId()).containsExactly("dlq-3", "dlq-2");
        assertThat(repository.countByStatus(ReliableMessageStatus.DEAD_LETTER)).isEqualTo(3L);

        assertThat(repository.replayDeadLetter("dlq-1")).isTrue();
        assertThat(repository.replayDeadLetter("dlq-1")).isFalse();
        assertThat(repository.replayDeadLetter("  ")).isFalse();
        ReliableMessage replayedOne = repository.findByMessageId("dlq-1").orElseThrow();
        assertThat(replayedOne.status()).isEqualTo(ReliableMessageStatus.PENDING);
        assertThat(replayedOne.retryTimes()).isZero();
        assertThat(replayedOne.lastError()).isEmpty();

        assertThat(repository.deleteDeadLettersBefore(baseTime.plusSeconds(150L), 10)).isEqualTo(1);
        assertThat(repository.findByMessageId("dlq-2")).isEmpty();

        assertThat(repository.replayDeadLetters(10)).isEqualTo(1);
        assertThat(repository.findByMessageId("dlq-3").orElseThrow().status())
                .isEqualTo(ReliableMessageStatus.PENDING);
        assertThat(repository.countByStatus(ReliableMessageStatus.DEAD_LETTER)).isZero();
    }

    public record OrderPayload(String orderNo, BigDecimal amount, Instant createdAt) {
    }

    private MessageEnvelope<Map<String, Object>> envelope(String messageId) {
        return new MessageEnvelope<>(
                messageId,
                "order.created",
                "created",
                Map.of("orderNo", messageId, "amount", new BigDecimal("199.90")),
                Map.of("X-Trace-Id", "trace-1"),
                Instant.parse("2026-05-25T00:00:00Z")
        );
    }
}
