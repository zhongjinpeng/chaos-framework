package com.chaos.mq.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.mq.inbox.InboxTemplate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.JdbcDatabaseContainer;

/**
 * 消费端 Inbox 在真实数据库上的契约：并发重复投递只生效一次，业务失败时去重记录一起回滚。
 *
 * @author Michael
 * @since 4.4.0
 */
abstract class JdbcInboxDatabaseIT {

    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private JdbcInboxRepository repository;
    private InboxTemplate inbox;

    protected abstract JdbcDatabaseContainer<?> database();

    protected abstract String schemaScript();

    @BeforeEach
    void setUp() {
        JdbcDatabaseContainer<?> database = database();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(database.getJdbcUrl(), database.getUsername(),
                database.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("drop table if exists chaos_mq_inbox");
        jdbc.execute("drop table if exists it_effect");
        new ResourceDatabasePopulator(new ClassPathResource(schemaScript())).execute(dataSource);
        jdbc.execute("create table it_effect (message_id varchar(64) not null)");
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        repository = new JdbcInboxRepository(jdbc, null);
        inbox = new InboxTemplate(repository, action -> Boolean.TRUE.equals(
                transactions.execute(status -> action.getAsBoolean())), Clock.systemUTC());
    }

    @Test
    void concurrentDuplicatesShouldTakeEffectOnce() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 8; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return inbox.executeOnce("g", "t", "m1", () -> effect("m1"));
                }));
            }
            start.countDown();
            int executed = 0;
            for (Future<Boolean> result : results) {
                executed += result.get() ? 1 : 0;
            }
            assertThat(executed).isEqualTo(1);
        }
        assertThat(effects()).isEqualTo(1);
    }

    @Test
    void failureShouldRollBackRecordSoRedeliveryRunsAgain() {
        assertThatThrownBy(() -> inbox.executeOnce("g", "t", "m2", () -> {
            effect("m2");
            throw new IllegalStateException("boom");
        })).hasMessage("boom");
        assertThat(effects()).isZero();
        assertThat(inbox.executeOnce("g", "t", "m2", () -> effect("m2"))).isTrue();
        assertThat(inbox.executeOnce("g", "t", "m2", () -> effect("m2"))).isFalse();
        assertThat(inbox.executeOnce("other", "t", "m2", () -> effect("m2"))).as("不同消费组互不影响").isTrue();
        assertThat(effects()).isEqualTo(2);
    }

    @Test
    void cleanupShouldDeleteOnlyExpiredRecordsInBatches() {
        Instant now = Instant.now();
        for (int i = 0; i < 5; i++) {
            String id = "old-" + i;
            transactions.executeWithoutResult(status ->
                    repository.register("g", "t", id, now.minus(Duration.ofDays(40))));
        }
        transactions.executeWithoutResult(status -> repository.register("g", "t", "new", now));
        Instant threshold = now.minus(Duration.ofDays(30));
        assertThat(repository.deleteBefore(threshold, 3)).isEqualTo(3);
        assertThat(repository.deleteBefore(threshold, 3)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from chaos_mq_inbox", Integer.class)).isEqualTo(1);
    }

    private void effect(String id) {
        jdbc.update("insert into it_effect (message_id) values (?)", id);
    }

    private int effects() {
        return jdbc.queryForObject("select count(*) from it_effect", Integer.class);
    }
}
