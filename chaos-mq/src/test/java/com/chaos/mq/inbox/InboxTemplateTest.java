package com.chaos.mq.inbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.consumer.MessageConsumer;
import com.chaos.mq.consumer.ReliableMessageConsumerFactory;
import com.chaos.mq.jdbc.InboxSchemaVerifier;
import com.chaos.mq.jdbc.JdbcInboxRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Inbox 去重与业务写入同事务提交的测试（H2）。
 */
class InboxTemplateTest {

    private EmbeddedDatabase database;

    private JdbcTemplate jdbcTemplate;

    private JdbcInboxRepository repository;

    private InboxTemplate inbox;

    @BeforeEach
    void setUp() {
        database = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-mq-inbox-schema-h2.sql")).execute(database);
        jdbcTemplate = new JdbcTemplate(database);
        jdbcTemplate.execute("create table biz (note varchar(32))");
        repository = new JdbcInboxRepository(jdbcTemplate, null);
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(database));
        inbox = new InboxTemplate(repository,
                action -> Boolean.TRUE.equals(transactions.execute(status -> action.getAsBoolean())),
                Clock.systemUTC());
    }

    @AfterEach
    void tearDown() {
        database.shutdown();
    }

    @Test
    void duplicateDeliveryShouldNotRunBusinessTwice() {
        MessageConsumer<String> consumer = factory("orders").wrap(message -> insertBusinessRow());

        consumer.consume(message("m-1"));
        consumer.consume(message("m-1"));
        consumer.consume(message("m-2"));

        assertThat(businessRows()).isEqualTo(2);
    }

    @Test
    void failedBusinessShouldRollBackRegistrationSoRedeliveryRunsAgain() {
        assertThatThrownBy(() -> inbox.executeOnce("orders", message("m-1"), () -> {
            insertBusinessRow();
            throw new IllegalStateException("boom");
        })).hasMessage("boom");
        assertThat(businessRows()).isZero();

        assertThat(inbox.executeOnce("orders", message("m-1"), this::insertBusinessRow)).isTrue();
        assertThat(businessRows()).isEqualTo(1);
    }

    @Test
    void differentConsumerGroupsShouldEachProcessTheMessage() {
        MessageConsumer<String> orders = factory("orders").wrap(message -> insertBusinessRow());
        MessageConsumer<String> billing = factory("orders").withConsumerGroup("billing")
                .wrap(message -> insertBusinessRow());

        orders.consume(message("m-1"));
        billing.consume(message("m-1"));

        assertThat(businessRows()).isEqualTo(2);
    }

    @Test
    void concurrentDeliveryShouldWaitForTheFirstTransactionAndThenSkip() throws Exception {
        CountDownLatch firstRegistered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = executor.submit(() -> inbox.executeOnce("orders", message("m-1"), () -> {
                insertBusinessRow();
                firstRegistered.countDown();
                await(releaseFirst);
            }));
            assertThat(firstRegistered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Boolean> second = executor.submit(
                    () -> inbox.executeOnce("orders", message("m-1"), this::insertBusinessRow));
            Thread.sleep(100);
            assertThat(second.isDone()).isFalse();
            releaseFirst.countDown();

            assertThat(first.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(5, TimeUnit.SECONDS)).isFalse();
        }
        assertThat(businessRows()).isEqualTo(1);
    }

    @Test
    void registrationOutsideTransactionShouldBeRejected() {
        assertThatThrownBy(() -> repository.register("g", "t", "m", Instant.now()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("transaction");
    }

    @Test
    void cleanupShouldOnlyDeleteExpiredRecordsWithinLimit() {
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(database));
        Instant old = Instant.parse("2026-01-01T00:00:00Z");
        for (String id : List.of("a", "b", "c")) {
            transactions.execute(status -> repository.register("g", "t", id, old));
        }
        transactions.execute(status -> repository.register("g", "t", "new", Instant.parse("2026-03-01T00:00:00Z")));

        Instant cutoff = Instant.parse("2026-02-01T00:00:00Z");
        assertThat(repository.deleteBefore(cutoff, 2)).isEqualTo(2);
        assertThat(repository.deleteBefore(cutoff, 2)).isEqualTo(1);
        assertThat(repository.deleteBefore(cutoff, 2)).isZero();
        assertThat(jdbcTemplate.queryForList("select message_id from chaos_mq_inbox", String.class))
                .containsExactly("new");
    }

    @Test
    void missingTableShouldPointToTheSchemaScript() {
        assertThat(InboxSchemaVerifier.verify(jdbcTemplate, null)).isEmpty();
        assertThat(InboxSchemaVerifier.verify(jdbcTemplate, "missing_inbox")).hasValueSatisfying(diagnostic ->
                assertThat(diagnostic.format()).contains("chaos-mq-inbox-schema-h2.sql", "missing_inbox"));
        assertThatThrownBy(() -> new JdbcInboxRepository(jdbcTemplate, "a;drop"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private ReliableMessageConsumerFactory factory(String group) {
        return new ReliableMessageConsumerFactory(null, true, group, "app", Duration.ofDays(1), Duration.ofMinutes(5))
                .withInbox(inbox);
    }

    private void insertBusinessRow() {
        jdbcTemplate.update("insert into biz (note) values ('x')");
    }

    private int businessRows() {
        return jdbcTemplate.queryForObject("select count(*) from biz", Integer.class);
    }

    private static MessageEnvelope<String> message(String id) {
        return new MessageEnvelope<>(id, "order.paid", null, "body", Map.of(), null);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
