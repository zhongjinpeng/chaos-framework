package com.chaos.autoconfigure.mq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.domain.event.IntegrationEvent;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.consumer.ReliableMessageConsumerFactory;
import tools.jackson.databind.ObjectMapper;
import com.chaos.mq.MessagePublisher;
import com.chaos.mq.kafka.ChaosKafkaRecordInterceptor;
import com.chaos.mq.kafka.KafkaDeadLetterEndpoint;
import com.chaos.mq.kafka.KafkaMessagePublisher;
import com.chaos.mq.reliable.ExponentialRetryBackoffStrategy;
import com.chaos.mq.reliable.FixedRetryBackoffStrategy;
import com.chaos.mq.reliable.OutboxMessageRepository;
import com.chaos.mq.reliable.OutboxPublisher;
import com.chaos.mq.reliable.actuate.OutboxOpsEndpoint;
import com.chaos.service.event.IntegrationEventOutboxPort;
import com.chaos.mq.reliable.ReliableMessageDispatcher;
import com.chaos.mq.rocketmq.RocketMqListenerContainerPostProcessor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import com.chaos.mq.consumer.MessageConsumer;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.transaction.KafkaAwareTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/**
 * MQ 自动装配测试。
 */
class ChaosMqAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosMqAutoConfiguration.class, ChaosMqOutboxAutoConfiguration.class))
            .withPropertyValues("chaos.mq.outbox.dispatcher.initial-delay=1h");

    /**
     * 生产模式下用 * 信任全部 topic 时给出启动诊断告警；既无签名密钥也无白名单时提示租户 / 用户不会还原；
     * 配置白名单、签名密钥或关闭还原后没有提示。
     */
    @Test
    void shouldDiagnoseContextHeaderTrustConfiguration() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true",
                        "chaos.mq.consumer.trusted-topics=*")
                .run(context -> assertThat(contextHeaderTrustFindings(context)).singleElement()
                        .satisfies(finding -> {
                            assertThat(finding.severity())
                                    .isEqualTo(com.chaos.autoconfigure.diagnostics.ChaosFeatureReport.Severity.WARN);
                            assertThat(finding.fix()).contains("chaos.mq.context-signature.secret");
                        }));
        contextRunner.withPropertyValues("chaos.mq.consumer.trusted-topics=*")
                .run(context -> assertThat(contextHeaderTrustFindings(context)).isEmpty());
        contextRunner.run(context -> assertThat(contextHeaderTrustFindings(context)).singleElement()
                .satisfies(finding -> {
                    assertThat(finding.severity())
                            .isEqualTo(com.chaos.autoconfigure.diagnostics.ChaosFeatureReport.Severity.INFO);
                    assertThat(finding.fix()).contains("chaos.mq.consumer.trusted-topics");
                }));
        contextRunner.withPropertyValues("chaos.mq.consumer.trusted-topics=order.*")
                .run(context -> assertThat(contextHeaderTrustFindings(context)).isEmpty());
        contextRunner.withPropertyValues("chaos.mq.consumer.trust-context-headers=false")
                .run(context -> assertThat(contextHeaderTrustFindings(context)).isEmpty());
        contextRunner.withPropertyValues(
                        "chaos.mq.context-signature.secret=0123456789abcdef0123456789abcdef-current")
                .run(context -> {
                    assertThat(context).hasSingleBean(com.chaos.mq.context.ContextHeaderSigner.class);
                    assertThat(contextHeaderTrustFindings(context)).isEmpty();
                });
    }

    /**
     * 未配置签名密钥时不注册签名器；密钥过短时启动失败并给出可操作的诊断。
     */
    @Test
    void shouldRegisterContextHeaderSignerOnlyWithValidSecret() {
        contextRunner.run(context ->
                assertThat(context).doesNotHaveBean(com.chaos.mq.context.ContextHeaderSigner.class));
        contextRunner.withPropertyValues("chaos.mq.context-signature.secret=too-short")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("chaos.mq.context-signature.secret"));
    }

    private static java.util.List<com.chaos.autoconfigure.diagnostics.ChaosFeatureReport.Finding>
            contextHeaderTrustFindings(org.springframework.context.ApplicationContext context) {
        return context.getBean("chaosMqContextHeaderTrustDiagnosticRule",
                com.chaos.autoconfigure.diagnostics.ChaosDiagnosticRule.class).evaluate(null);
    }

    /**
     * 存在 KafkaTemplate 和 JdbcOperations 时应装配完整 outbox 链路，且写入端不顶替真实发布器。
     */
    @Test
    void shouldWireOutboxChainWithRealPublisher() {
        contextRunner
                .withBean(KafkaTemplate.class, () -> mock(KafkaTemplate.class))
                .withBean(JdbcOperations.class, () -> mock(JdbcTemplate.class))
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(MessagePublisher.class);
                    assertThat(context.getBean(MessagePublisher.class)).isInstanceOf(KafkaMessagePublisher.class);
                    assertThat(context).hasSingleBean(OutboxMessageRepository.class);
                    assertThat(context).hasSingleBean(OutboxPublisher.class);
                    assertThat(context).hasSingleBean(ReliableMessageDispatcher.class);
                    assertThat(context).hasSingleBean(ChaosMqOutboxAutoConfiguration.OutboxDispatchLifecycle.class);
                    assertThat(context.getBean(ChaosMqOutboxAutoConfiguration.OutboxDispatchLifecycle.class).isRunning())
                            .isTrue();
                });
    }

    /**
     * 没有真实发布器时只注册 outbox 写入端，不启动派发器。
     */
    /**
     * 回归测试：集成事件输出端口必须随 outbox 写入端一起注册。
     *
     * <p>端口位于嵌套配置类，曾以 {@code @ConditionalOnBean(OutboxPublisher.class)} 为条件；嵌套类先于外层
     * {@code @Bean} 处理，导致条件恒为 false，所有经 {@code OutboxIntegrationEventRelay} 发布的集成事件被丢弃。</p>
     */
    @Test
    void shouldRegisterIntegrationEventOutboxPortTogetherWithOutboxPublisher() {
        contextRunner
                .withBean(JdbcOperations.class, () -> mock(JdbcTemplate.class))
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .run(context -> {
                    assertThat(context).hasSingleBean(OutboxPublisher.class);
                    assertThat(context).hasSingleBean(IntegrationEventOutboxPort.class);
                });
    }

    @Test
    void shouldNotRegisterDispatcherWithoutPublisher() {
        contextRunner
                .withBean(JdbcOperations.class, () -> mock(JdbcTemplate.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(OutboxPublisher.class);
                    assertThat(context).doesNotHaveBean(ReliableMessageDispatcher.class);
                });
    }

    /**
     * 派发器可以通过配置关闭。
     */
    @Test
    void shouldAllowDisablingDispatcher() {
        contextRunner
                .withBean(KafkaTemplate.class, () -> mock(KafkaTemplate.class))
                .withBean(JdbcOperations.class, () -> mock(JdbcTemplate.class))
                .withPropertyValues("chaos.mq.outbox.dispatcher.enabled=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(OutboxPublisher.class);
                    assertThat(context).doesNotHaveBean(ReliableMessageDispatcher.class);
                });
    }

    /**
     * 消费组默认取应用名，存在幂等存储时启用消费幂等。
     */
    @Test
    void shouldRegisterConsumerFactoryWithApplicationNameAsGroup() {
        contextRunner
                .withPropertyValues("spring.application.name=order-service")
                .withBean(IdempotentRepository.class, InMemoryIdempotentRepository::new)
                .run(context -> {
                    ReliableMessageConsumerFactory factory = context.getBean(ReliableMessageConsumerFactory.class);
                    assertThat(factory.consumerGroup()).isEqualTo("order-service");
                    assertThat(factory.idempotentEnabled()).isTrue();
                });
    }

    /**
     * 只发送不消费的服务没有幂等存储也能启动；真正包装消费者时才报错。
     */
    @Test
    void shouldStartWithoutIdempotentRepositoryButFailOnWrap() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            ReliableMessageConsumerFactory factory = context.getBean(ReliableMessageConsumerFactory.class);
            assertThatThrownBy(() -> factory.wrap(message -> { }))
                    .isInstanceOf(ChaosDiagnosticException.class);
        });
    }

    /**
     * 关闭消费幂等后不要求幂等存储。
     */
    @Test
    void shouldAllowDisablingConsumerIdempotency() {
        contextRunner
                .withPropertyValues("chaos.mq.consumer.idempotent-enabled=false", "chaos.mq.consumer.group=billing")
                .run(context -> {
                    ReliableMessageConsumerFactory factory = context.getBean(ReliableMessageConsumerFactory.class);
                    assertThat(factory.wrap(message -> { })).isNotNull();
                    assertThat(factory.consumerGroup()).isEqualTo("billing");
                });
    }

    /**
     * 应注册死信存量 gauge、按开关启用 OutboxOpsEndpoint 与 Kafka 消费拦截器/DLT 处理器，并透传 IntegrationEvent.traceId()。
     */
    @Test
    void shouldRegisterDeadLetterGaugeOpsEndpointKafkaInterceptorAndPropagateEventTraceId() {
        List<MessageEnvelope<?>> captured = new ArrayList<>();
        contextRunner
                .withBean(JdbcOperations.class, () -> mock(JdbcTemplate.class))
                .withBean(OutboxPublisher.class, () -> captured::add)
                .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues(
                        "chaos.mq.outbox.ops-endpoint.enabled=true",
                        "chaos.mq.consumer.kafka-error-handler.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(OutboxOpsEndpoint.class);
                    assertThat(context).hasSingleBean(ChaosKafkaRecordInterceptor.class);
                    assertThat(context).hasSingleBean(CommonErrorHandler.class);
                    SimpleMeterRegistry meterRegistry = context.getBean(SimpleMeterRegistry.class);
                    assertThat(meterRegistry.find(ChaosMeterNames.MQ_OUTBOX_PENDING).gauge()).isNotNull();
                    assertThat(meterRegistry.find(ChaosMeterNames.MQ_OUTBOX_DEAD_LETTER).gauge()).isNotNull();

                    IntegrationEventOutboxPort port = context.getBean(IntegrationEventOutboxPort.class);
                    port.enqueue("order.events", new IntegrationEvent() {
                        @Override
                        public String eventId() {
                            return "evt-1";
                        }

                        @Override
                        public String eventType() {
                            return "order.paid";
                        }

                        @Override
                        public String aggregateId() {
                            return "ord-1";
                        }

                        @Override
                        public String tenantId() {
                            return "t-1";
                        }

                        @Override
                        public String traceId() {
                            return "explicit-trace-id-001";
                        }

                        @Override
                        public Instant occurredAt() {
                            return Instant.parse("2026-05-26T00:00:00Z");
                        }
                    });
                    assertThat(captured).singleElement().satisfies(envelope -> {
                        assertThat(envelope.headers()).containsEntry(ChaosHeaders.TRACE_ID, "explicit-trace-id-001");
                        assertThat(envelope.headers()).containsEntry(ChaosHeaders.TENANT_ID, "t-1");
                    });
                });
    }

    @Test
    void outboxGaugeCacheShouldThrottleCountQueriesWithinFiveSecondTtl() {
        AtomicLong fakeNanoTime = new AtomicLong(1_000_000L);
        AtomicInteger loadCalls = new AtomicInteger();
        AtomicLong repoCount = new AtomicLong(42L);
        ChaosMqOutboxAutoConfiguration.OutboxGaugeCache cache =
                new ChaosMqOutboxAutoConfiguration.OutboxGaugeCache(
                        () -> {
                            loadCalls.incrementAndGet();
                            return repoCount.get();
                        },
                        Duration.ofSeconds(5),
                        fakeNanoTime::get);

        assertThat(cache.getAsLong()).isEqualTo(42L);
        repoCount.set(99L);
        fakeNanoTime.addAndGet(Duration.ofSeconds(4).toNanos());
        assertThat(cache.getAsLong()).isEqualTo(42L);
        assertThat(loadCalls.get()).isEqualTo(1);

        fakeNanoTime.addAndGet(Duration.ofSeconds(2).toNanos());
        assertThat(cache.getAsLong()).isEqualTo(99L);
        assertThat(loadCalls.get()).isEqualTo(2);
    }

    /**
     * 默认注册等待占位的错误处理器；业务自定义处理器或 Kafka 事务存在时让位。
     */
    @Test
    void shouldRegisterDefaultKafkaErrorHandlerUnlessCustomizedOrTransactional() {
        contextRunner.run(context -> assertThat(context).hasBean("chaosKafkaDefaultErrorHandler"));
        contextRunner.withBean("customErrorHandler", CommonErrorHandler.class, () -> mock(CommonErrorHandler.class))
                .run(context -> assertThat(context).hasSingleBean(CommonErrorHandler.class)
                        .hasBean("customErrorHandler"));
        contextRunner.withBean(KafkaAwareTransactionManager.class, () -> mock(KafkaAwareTransactionManager.class))
                .run(context -> assertThat(context).doesNotHaveBean(CommonErrorHandler.class));
    }

    @Test
    void shouldSelectRetryStrategyByConfiguration() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(FixedRetryBackoffStrategy.class));
        contextRunner.withPropertyValues("chaos.mq.outbox.dispatcher.retry-strategy=exponential")
                .run(context -> assertThat(context).hasSingleBean(ExponentialRetryBackoffStrategy.class));
        contextRunner.withPropertyValues("chaos.mq.outbox.dispatcher.retry-strategy=exponential",
                        "chaos.mq.outbox.dispatcher.retry-max-backoff=1s")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRegisterRocketMqAutoWrapUnlessDisabled() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(RocketMqListenerContainerPostProcessor.class));
        contextRunner.withPropertyValues("chaos.mq.consumer.rocketmq-auto-wrap=false")
                .run(context -> assertThat(context).doesNotHaveBean(RocketMqListenerContainerPostProcessor.class));
    }

    @Test
    void shouldExposeRocketMqDeadLetterEndpointOnlyWhenEnabled() {
        ApplicationContextRunner rocketmq = contextRunner.withBean(
                org.apache.rocketmq.spring.core.RocketMQTemplate.class,
                () -> org.mockito.Mockito.mock(org.apache.rocketmq.spring.core.RocketMQTemplate.class));
        rocketmq.run(context -> assertThat(context)
                .doesNotHaveBean(com.chaos.mq.rocketmq.RocketMqDeadLetterEndpoint.class));
        rocketmq.withPropertyValues("chaos.mq.consumer.rocketmq-dead-letter.replay-endpoint-enabled=true")
                .run(context -> assertThat(context)
                        .hasSingleBean(com.chaos.mq.rocketmq.RocketMqDeadLetterEndpoint.class)
                        .hasSingleBean(com.chaos.mq.rocketmq.RocketMqDeadLetterReplayer.class));
        contextRunner.withPropertyValues("chaos.mq.consumer.rocketmq-dead-letter.replay-endpoint-enabled=true")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(com.chaos.mq.rocketmq.RocketMqDeadLetterEndpoint.class));
    }

    @Test
    void shouldExposeKafkaDeadLetterEndpointOnlyWhenEnabled() {
        ApplicationContextRunner kafka = contextRunner
                .withBean(ConsumerFactory.class, () -> new DefaultKafkaConsumerFactory<>(Map.of()))
                .withBean(ProducerFactory.class, () -> new DefaultKafkaProducerFactory<>(Map.of()));
        kafka.run(context -> assertThat(context).doesNotHaveBean(KafkaDeadLetterEndpoint.class));
        kafka.withPropertyValues("chaos.mq.consumer.kafka-error-handler.replay-endpoint-enabled=true")
                .run(context -> assertThat(context).hasSingleBean(KafkaDeadLetterEndpoint.class));
    }
    /**
     * 抢占事务管理器只选择管理 JdbcTemplate 数据源的那个（展开 TransactionAwareDataSourceProxy），
     * 不会误选 Kafka 等其他事务管理器；找不到时不退回唯一的事务管理器，不使用 SKIP LOCKED。
     */
    @Test
    void shouldPickTransactionManagerOfOutboxDataSource() {
        DataSource outboxDataSource = mock(DataSource.class);
        DataSourceTransactionManager matching = new DataSourceTransactionManager(outboxDataSource);
        DataSourceTransactionManager other = new DataSourceTransactionManager(mock(DataSource.class));
        KafkaAwareTransactionManager<?, ?> kafka = mock(KafkaAwareTransactionManager.class);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("kafkaTransactionManager", kafka);
        beans.addBean("otherTransactionManager", other);
        beans.addBean("transactionManager", matching);
        ObjectProvider<PlatformTransactionManager> managers = beans.getBeanProvider(PlatformTransactionManager.class);

        assertThat(ChaosMqAutoConfiguration.JdbcOutboxConfiguration.claimTransactionManager(
                new JdbcTemplate(outboxDataSource), managers)).isSameAs(matching);
        assertThat(ChaosMqAutoConfiguration.JdbcOutboxConfiguration.claimTransactionManager(
                new JdbcTemplate(mock(DataSource.class)), managers)).isNull();

        StaticListableBeanFactory single = new StaticListableBeanFactory();
        single.addBean("transactionManager", other);
        assertThat(ChaosMqAutoConfiguration.JdbcOutboxConfiguration.claimTransactionManager(
                mock(JdbcTemplate.class), single.getBeanProvider(PlatformTransactionManager.class))).isNull();

        // 唯一的事务管理器是 KafkaTransactionManager：不能用于 SELECT FOR UPDATE
        StaticListableBeanFactory kafkaOnly = new StaticListableBeanFactory();
        kafkaOnly.addBean("kafkaTransactionManager", kafka);
        assertThat(ChaosMqAutoConfiguration.JdbcOutboxConfiguration.claimTransactionManager(
                new JdbcTemplate(outboxDataSource), kafkaOnly.getBeanProvider(PlatformTransactionManager.class)))
                .isNull();

        // JdbcTemplate 使用 TransactionAwareDataSourceProxy 包装同一数据源
        StaticListableBeanFactory proxied = new StaticListableBeanFactory();
        proxied.addBean("kafkaTransactionManager", kafka);
        proxied.addBean("transactionManager", matching);
        assertThat(ChaosMqAutoConfiguration.JdbcOutboxConfiguration.claimTransactionManager(
                new JdbcTemplate(new TransactionAwareDataSourceProxy(outboxDataSource)),
                proxied.getBeanProvider(PlatformTransactionManager.class))).isSameAs(matching);

        // 暴露 getDataSource() 的事务管理器（JPA / Hibernate）同样可用
        JpaLikeTransactionManager jpaLike = new JpaLikeTransactionManager(outboxDataSource);
        StaticListableBeanFactory jpa = new StaticListableBeanFactory();
        jpa.addBean("transactionManager", jpaLike);
        assertThat(ChaosMqAutoConfiguration.JdbcOutboxConfiguration.claimTransactionManager(
                new JdbcTemplate(outboxDataSource), jpa.getBeanProvider(PlatformTransactionManager.class)))
                .isSameAs(jpaLike);
    }

    /**
     * 模拟 JpaTransactionManager：资源工厂不是 DataSource，但通过 getDataSource() 暴露其管理的数据源。
     */
    static final class JpaLikeTransactionManager extends AbstractPlatformTransactionManager {

        private final DataSource dataSource;

        JpaLikeTransactionManager(DataSource dataSource) {
            this.dataSource = dataSource;
        }

        public DataSource getDataSource() {
            return dataSource;
        }

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }

    /**
     * 强制 skip-locked 但没有事务管理器时启动失败并给出诊断；conditional-update 不需要事务管理器。
     */
    @Test
    void skipLockedClaimStrategyShouldRequireTransactionManager() {
        contextRunner
                .withBean(JdbcOperations.class, () -> mock(JdbcTemplate.class))
                .withPropertyValues("chaos.mq.outbox.claim-strategy=skip-locked")
                .run(context -> assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(ChaosDiagnosticException.class));
        contextRunner
                .withBean(JdbcOperations.class, () -> mock(JdbcTemplate.class))
                .withPropertyValues("chaos.mq.outbox.claim-strategy=conditional-update",
                        "chaos.mq.outbox.strict-ordering=false")
                .run(context -> assertThat(context).hasSingleBean(OutboxMessageRepository.class));
        // 事务管理器不管理 outbox 数据源（如 KafkaTransactionManager）：skip-locked 同样启动失败
        contextRunner
                .withBean(JdbcOperations.class, () -> mock(JdbcTemplate.class))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withPropertyValues("chaos.mq.outbox.claim-strategy=skip-locked")
                .run(context -> assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(ChaosDiagnosticException.class));
        // auto 下不匹配时回退条件 UPDATE，仍可启动
        contextRunner
                .withBean(JdbcOperations.class, () -> mock(JdbcTemplate.class))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withPropertyValues("chaos.mq.outbox.strict-ordering=false")
                .run(context -> assertThat(context).hasSingleBean(OutboxMessageRepository.class));
    }

    /**
     * 开启 Inbox 后去重与业务写入同事务，且不再要求 Redis 幂等存储；没有匹配的事务管理器时启动失败。
     */
    @Test
    void shouldUseInboxForConsumersWhenEnabled() {
        contextRunner.withPropertyValues("chaos.mq.consumer.inbox.enabled=true")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining("chaos.mq.consumer.inbox.enabled"));

        EmbeddedDatabase database = new EmbeddedDatabaseBuilder().generateUniqueName(true)
                .setType(EmbeddedDatabaseType.H2).addScript("db/chaos-mq-inbox-schema-h2.sql").build();
        try {
            ApplicationContextRunner jdbc = contextRunner
                    .withPropertyValues("chaos.mq.consumer.inbox.enabled=true", "chaos.mq.consumer.group=orders",
                            "chaos.mq.outbox.enabled=false")
                    .withBean(JdbcTemplate.class, () -> new JdbcTemplate(database));
            jdbc.run(context -> assertThat(context).hasFailed().getFailure()
                    .hasStackTraceContaining("inbox 数据源的事务管理器"));
            jdbc.withBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(database))
                    .run(context -> {
                        assertThat(context).hasNotFailed().hasBean("chaosInboxCleanupTask");
                        List<String> consumed = new ArrayList<>();
                        MessageConsumer<String> consumer = context.getBean(ReliableMessageConsumerFactory.class)
                                .wrap(message -> consumed.add(message.messageId()));
                        MessageEnvelope<String> message =
                                new MessageEnvelope<>("m-1", "order.paid", null, "body", Map.of(), null);
                        consumer.consume(message);
                        consumer.consume(message);
                        assertThat(consumed).containsExactly("m-1");
                    });
        } finally {
            database.shutdown();
        }
    }
}
