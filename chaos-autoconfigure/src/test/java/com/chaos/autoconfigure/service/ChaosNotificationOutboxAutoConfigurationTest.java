package com.chaos.autoconfigure.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.autoconfigure.mq.ChaosMqAutoConfiguration;
import com.chaos.autoconfigure.mq.ChaosMqOutboxAutoConfiguration;
import com.chaos.core.context.RequestContext;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessagePublisher;
import com.chaos.mq.reliable.OutboxPublisher;
import com.chaos.mq.reliable.ReliableMessageDispatcher;
import com.chaos.service.notify.Notification;
import com.chaos.service.notify.NotificationChannel;
import com.chaos.service.notify.NotificationException;
import com.chaos.service.notify.NotificationOutbox;
import com.chaos.service.notify.NotificationService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 可靠通知端到端测试：真实 outbox 表、真实派发器，手动触发派发。
 *
 * @author Michael
 * @since 4.4.0
 */
class ChaosNotificationOutboxAutoConfigurationTest {

    private final RecordingChannel channel = new RecordingChannel();

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class, ChaosMqAutoConfiguration.class,
                    ChaosMqOutboxAutoConfiguration.class, ChaosNotificationAutoConfiguration.class,
                    ChaosNotificationOutboxAutoConfiguration.class))
            .withBean(DataSource.class, () -> new EmbeddedDatabaseBuilder().generateUniqueName(true)
                    .setType(EmbeddedDatabaseType.H2).addScript("db/chaos-mq-outbox-schema.sql").build())
            .withUserConfiguration(TransactionConfiguration.class)
            .withBean(NotificationChannel.class, () -> channel)
            .withPropertyValues(
                    "chaos.mq.outbox.dispatcher.initial-delay=1h",
                    "chaos.mq.outbox.dispatcher.retry-backoff=1ms");

    @AfterEach
    void tearDown() {
        RequestContext.clear();
    }

    @Test
    void committedNotificationShouldBeRetriedPerRecipientWithTenantAndStableKey() {
        contextRunner.withPropertyValues("chaos.service.notify.outbox-enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            NotificationService service = context.getBean(NotificationService.class);
            ReliableMessageDispatcher dispatcher = context.getBean(ReliableMessageDispatcher.class);
            TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            Notification notification = new Notification("sms", List.of("ok", "flaky"), "标题", "内容", Map.of("k", "v"));

            transaction.executeWithoutResult(status -> {
                service.sendReliably(notification);
                status.setRollbackOnly();
            });
            dispatcher.dispatchDueMessages(10);
            assertThat(channel.attempts).as("业务回滚时不发送").isEmpty();

            RequestContext.setTenantId("t1");
            transaction.executeWithoutResult(status -> service.sendReliably(notification));
            RequestContext.clear();
            assertThat(channel.attempts).as("提交前后都不在调用线程发送").isEmpty();

            dispatcher.dispatchDueMessages(10);
            Thread.sleep(50);
            dispatcher.dispatchDueMessages(10);

            assertThat(channel.attempts).extracting(Attempt::recipient).containsExactly("ok", "flaky", "flaky");
            assertThat(channel.attempts).extracting(Attempt::tenantId).containsOnly("t1");
            assertThat(channel.attempts).extracting(Attempt::key).doesNotContainNull().hasSize(3);
            assertThat(channel.attempts.get(1).key()).isEqualTo(channel.attempts.get(2).key());
            assertThat(context.getBean(JdbcTemplate.class).queryForList(
                    "select status from chaos_mq_outbox", String.class)).containsOnly("SENT");
            assertThat(RequestContext.tenantId()).as("派发后不残留租户").isEmpty();
        });
    }

    @Test
    void otherTopicsShouldStillGoToTheConfiguredPublisher() {
        List<String> published = new CopyOnWriteArrayList<>();
        contextRunner.withPropertyValues("chaos.service.notify.outbox-enabled=true")
                .withBean(MessagePublisher.class, () -> message -> published.add(message.topic()))
                .run(context -> {
                    context.getBean(OutboxPublisher.class).publish(
                            new MessageEnvelope<>("m1", "orders", null, Map.of("id", 1), Map.of(), Instant.now()));
                    context.getBean(NotificationService.class)
                            .sendReliably(new Notification("sms", List.of("ok"), "s", "c", null));

                    context.getBean(ReliableMessageDispatcher.class).dispatchDueMessages(10);

                    assertThat(published).containsExactly("orders");
                    assertThat(channel.attempts).hasSize(1);
                });
    }

    @Test
    void shouldBeDisabledByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(NotificationOutbox.class);
            assertThat(context).doesNotHaveBean(ReliableMessageDispatcher.class);
        });
    }

    @Configuration(proxyBeanMethods = false)
    static class TransactionConfiguration {

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }

    private record Attempt(String recipient, String tenantId, String key) {
    }

    private static final class RecordingChannel implements NotificationChannel {

        private final List<Attempt> attempts = new CopyOnWriteArrayList<>();

        @Override
        public String name() {
            return "sms";
        }

        @Override
        public void send(Notification notification) {
            String recipient = notification.recipients().getFirst();
            boolean first = attempts.stream().noneMatch(attempt -> attempt.recipient().equals(recipient));
            attempts.add(new Attempt(recipient, RequestContext.tenantId(),
                    notification.attributes().get("idempotencyKey")));
            if ("flaky".equals(recipient) && first) {
                throw new NotificationException("temporarily down", null);
            }
        }
    }
}
