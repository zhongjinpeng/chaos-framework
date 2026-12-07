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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.chaos.mq.MessagePublisher;
import com.chaos.mq.kafka.ChaosKafkaRecordInterceptor;
import com.chaos.mq.kafka.KafkaMessagePublisher;
import com.chaos.mq.reliable.OutboxMessageRepository;
import com.chaos.mq.reliable.OutboxPublisher;
import com.chaos.mq.reliable.actuate.OutboxOpsEndpoint;
import com.chaos.service.event.IntegrationEventOutboxPort;
import com.chaos.mq.reliable.ReliableMessageDispatcher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;

/**
 * MQ 自动装配测试。
 */
class ChaosMqAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosMqAutoConfiguration.class, ChaosMqOutboxAutoConfiguration.class))
            .withPropertyValues("chaos.mq.outbox.dispatcher.initial-delay=1h");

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
}
