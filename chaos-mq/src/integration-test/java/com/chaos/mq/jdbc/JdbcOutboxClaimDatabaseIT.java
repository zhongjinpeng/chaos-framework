package com.chaos.mq.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.reliable.ReliableMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.JdbcDatabaseContainer;

/**
 * 真实数据库上 outbox SKIP LOCKED 抢占与同键严格顺序契约，由各数据库子类提供容器与建表脚本。
 *
 * @author Michael
 * @since 1.0.0
 */
abstract class JdbcOutboxClaimDatabaseIT {

    private static final Instant NOW = Instant.parse("2026-12-07T08:00:00Z");

    private final ObjectMapper objectMapper = new ObjectMapper();

    private DataSource dataSource;

    private JdbcTemplate jdbcTemplate;

    /**
     * 数据库容器。
     */
    protected abstract JdbcDatabaseContainer<?> database();

    /**
     * 建表脚本 classpath 路径。
     */
    protected abstract String schemaScript();

    /**
     * 建表并清空数据。
     */
    @BeforeEach
    void setUp() {
        JdbcDatabaseContainer<?> database = database();
        dataSource = new DriverManagerDataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword());
        new ResourceDatabasePopulator(new ClassPathResource(schemaScript())).execute(dataSource);
        jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update("delete from chaos_mq_outbox");
    }

    /**
     * AUTO 是否解析为 SKIP LOCKED：只有 PostgreSQL 为 {@code true}，MySQL / MariaDB 回退条件 UPDATE。
     */
    protected abstract boolean autoSelectsSkipLocked();

    /**
     * AUTO 只在 PostgreSQL 上解析为 SKIP LOCKED；MySQL 上抢占查询会 filesort 并锁住所有匹配行，回退条件 UPDATE。
     */
    @Test
    void autoClaimStrategyShouldResolveByDatabase() {
        assertThat(repository(OutboxClaimStrategy.AUTO).useSkipLocked()).isEqualTo(autoSelectsSkipLocked());
    }

    /**
     * SKIP LOCKED 抢占（显式配置）：其他事务锁住的行被跳过，本实例直接抢后面的行而不是阻塞或空转。
     */
    @Test
    void skipLockedClaimShouldSkipRowsLockedByAnotherTransaction() throws Exception {
        JdbcOutboxMessageRepository repository = repository(OutboxClaimStrategy.SKIP_LOCKED);
        assertThat(repository.useSkipLocked()).isTrue();
        for (int i = 1; i <= 10; i++) {
            repository.save(ReliableMessage.pending(envelope("lock-" + i, null, i)));
        }
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> holder = pool.submit(() -> transactions().executeWithoutResult(status -> {
                jdbcTemplate.queryForList(
                        "select message_id from chaos_mq_outbox order by id limit 5 for update", String.class);
                locked.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

            List<ReliableMessage> claimed = repository.claimDueMessages(NOW.plusSeconds(1), 5, NOW.minusSeconds(300));

            assertThat(claimed).extracting(message -> message.message().messageId())
                    .containsExactly("lock-6", "lock-7", "lock-8", "lock-9", "lock-10");
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /**
     * 同键严格顺序：前一条未结束时后一条不会被抢占，前一条进入死信后放行。
     */
    @Test
    void shouldHoldBackSameOrderingKeyUntilPredecessorFinishes() {
        JdbcOutboxMessageRepository repository = repository(OutboxClaimStrategy.AUTO);
        repository.save(ReliableMessage.pending(envelope("a-1", "order-A", 1)));
        repository.save(ReliableMessage.pending(envelope("a-2", "order-A", 2)));
        repository.save(ReliableMessage.pending(envelope("b-1", "order-B", 3)));

        List<ReliableMessage> first = repository.claimDueMessages(NOW.plusSeconds(1), 10, NOW.minusSeconds(300));
        assertThat(first).extracting(message -> message.message().messageId())
                .containsExactlyInAnyOrder("a-1", "b-1");
        ReliableMessage a1 = first.stream().filter(m -> m.message().messageId().equals("a-1")).findFirst().orElseThrow();
        assertThat(repository.claimDueMessages(NOW.plusSeconds(2), 10, NOW.minusSeconds(300))).isEmpty();

        assertThat(repository.completeClaim(a1.deadLetter("poison"))).isTrue();
        assertThat(repository.claimDueMessages(NOW.plusSeconds(3), 10, NOW.minusSeconds(300)))
                .extracting(message -> message.message().messageId())
                .containsExactly("a-2");
    }

    private JdbcOutboxMessageRepository repository(OutboxClaimStrategy strategy) {
        return new JdbcOutboxMessageRepository(jdbcTemplate, objectMapper, "chaos_mq_outbox",
                transactions(), strategy, true);
    }

    private TransactionTemplate transactions() {
        TransactionTemplate template = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    private static MessageEnvelope<String> envelope(String messageId, String orderingKey, int sequence) {
        Map<String, String> headers = orderingKey == null ? Map.of() : Map.of(MessageHeaders.ORDERING_KEY, orderingKey);
        return new MessageEnvelope<>(messageId, "order.events", "CREATED", "payload-" + messageId, headers,
                NOW.minusSeconds(100 - sequence));
    }
}
