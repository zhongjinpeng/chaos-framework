package com.chaos.mq.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.RequestContext;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.consumer.ContextHeaderTrustPolicy;
import com.chaos.mq.consumer.MessageRetryLaterException;
import com.chaos.mq.consumer.ReliableMessageConsumerFactory;
import com.chaos.trace.TraceContext;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.support.KafkaUtils;

/**
 * Kafka 消费拦截器、错误处理器与容器后置处理器测试。
 */
class ChaosKafkaRecordInterceptorTest {

    private static final ThreadLocal<String> KAFKA_CUSTOM_CONTEXT = new ThreadLocal<>();

    static {
        ContextPropagation.register(new KafkaTestContextAccessor());
    }

    private static final class KafkaTestContextAccessor implements ContextAccessor<String> {
        @Override
        public String capture() {
            return KAFKA_CUSTOM_CONTEXT.get();
        }

        @Override
        public Scope restore(String snapshot) {
            String prev = KAFKA_CUSTOM_CONTEXT.get();
            KAFKA_CUSTOM_CONTEXT.set(snapshot);
            return () -> KAFKA_CUSTOM_CONTEXT.set(prev);
        }

        @Override
        public void clear() {
            KAFKA_CUSTOM_CONTEXT.remove();
        }
    }

    @SuppressWarnings("unchecked")
    private final Consumer<String, String> kafkaConsumer = mock(Consumer.class);

    @AfterEach
    void tearDown() {
        KAFKA_CUSTOM_CONTEXT.remove();
        TraceContext.clear();
    }

    @Test
    void shouldRestoreContextAndDeduplicateDuplicateRecords() {
        InMemoryIdempotentRepository repository = new InMemoryIdempotentRepository();
        ChaosKafkaRecordInterceptor<String, String> interceptor = new ChaosKafkaRecordInterceptor<>(
                repository, true, "order-svc", "order-svc", Duration.ofHours(1), Duration.ofMinutes(1),
                com.chaos.mq.consumer.ContextHeaderTrustPolicy.trustAll());
        ConsumerRecord<String, String> record = record("msg-100");

        ConsumerRecord<String, String> intercepted = interceptor.intercept(record, kafkaConsumer);
        assertThat(intercepted).isNotNull();
        assertThat(TraceContext.traceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(RequestContext.tenantId()).isEqualTo("tenant-k");
        assertThat(RequestContext.userId()).isEqualTo("u-99");
        assertThat(RequestContext.grayTag()).isEqualTo("gray-blue");

        KAFKA_CUSTOM_CONTEXT.set("leaked-route");
        interceptor.success(record, kafkaConsumer);
        interceptor.afterRecord(record, kafkaConsumer);
        assertThat(KAFKA_CUSTOM_CONTEXT.get()).isNull();
        assertThat(RequestContext.current()).isEmpty();

        assertThat(interceptor.intercept(record, kafkaConsumer)).isNull();
        assertThat(RequestContext.current()).isEmpty();
    }

    @Test
    void shouldCooperateWithExplicitReliableConsumerAdapterWithoutSelfLockConflict() {
        InMemoryIdempotentRepository repository = new InMemoryIdempotentRepository();
        ChaosKafkaRecordInterceptor<String, String> interceptor = new ChaosKafkaRecordInterceptor<>(
                repository, true, "order-svc", "order-svc", Duration.ofHours(1), Duration.ofMinutes(1));
        ReliableMessageConsumerFactory factory = new ReliableMessageConsumerFactory(
                repository, true, "order-svc", "order-svc", Duration.ofHours(1), Duration.ofMinutes(1));
        List<String> handled = new ArrayList<>();
        KafkaMessageConsumerAdapter<String> adapter = new KafkaMessageConsumerAdapter<>(
                factory.wrap(envelope -> handled.add(envelope.messageId())));

        ConsumerRecord<String, String> record = record("msg-reentrant");
        ConsumerRecord<String, String> active = interceptor.intercept(record, kafkaConsumer);
        assertThat(active).isNotNull();
        try {
            adapter.onMessage(active);
            interceptor.success(active, kafkaConsumer);
        } finally {
            interceptor.afterRecord(active, kafkaConsumer);
        }

        assertThat(handled).containsExactly("msg-reentrant");
        assertThat(interceptor.intercept(record, kafkaConsumer)).isNull();
    }

    @Test
    void shouldThrowRetryLaterOnConcurrentProcessingAndFailWhenRepositoryMissing() {
        InMemoryIdempotentRepository repository = new InMemoryIdempotentRepository();
        ChaosKafkaRecordInterceptor<String, String> first = new ChaosKafkaRecordInterceptor<>(
                repository, true, "order-svc", "order-svc", Duration.ofHours(1), Duration.ofMinutes(1));
        ChaosKafkaRecordInterceptor<String, String> second = new ChaosKafkaRecordInterceptor<>(
                repository, true, "order-svc", "order-svc", Duration.ofHours(1), Duration.ofMinutes(1));
        ConsumerRecord<String, String> record = record("msg-concurrent");

        Thread holder = new Thread(() -> {
            first.intercept(record, kafkaConsumer);
        });
        holder.start();
        try {
            holder.join();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        assertThatThrownBy(() -> second.intercept(record, kafkaConsumer))
                .isInstanceOf(MessageRetryLaterException.class);
        assertThat(RequestContext.current()).isEmpty();

        ChaosKafkaRecordInterceptor<String, String> missingRepoInterceptor = new ChaosKafkaRecordInterceptor<>(
                null, true, "order-svc", "order-svc", Duration.ofHours(1), Duration.ofMinutes(1));
        assertThatThrownBy(() -> missingRepoInterceptor.intercept(record, kafkaConsumer))
                .isInstanceOf(ChaosDiagnosticException.class);
        assertThat(RequestContext.current()).isEmpty();
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void shouldCreateErrorHandlerAndPostProcessContainerFactory() {
        KafkaOperations<String, Object> kafkaOperations = mock(KafkaOperations.class);
        CommonErrorHandler dltHandler = ChaosKafkaErrorHandlers.create(
                kafkaOperations, 2L, Duration.ofMillis(10), true, ".DLT");
        CommonErrorHandler logHandler = ChaosKafkaErrorHandlers.create(
                null, 1L, Duration.ZERO, false, "");
        assertThat(dltHandler).isNotNull();
        assertThat(logHandler).isNotNull();

        ChaosKafkaRecordInterceptor<Object, Object> interceptor = new ChaosKafkaRecordInterceptor<>(
                null, false, "grp", "app", Duration.ofHours(1), Duration.ofMinutes(1));
        KafkaContainerFactoryPostProcessor postProcessor = new KafkaContainerFactoryPostProcessor(
                () -> interceptor, () -> dltHandler);
        ConcurrentKafkaListenerContainerFactory factory = new ConcurrentKafkaListenerContainerFactory();
        Object processed = postProcessor.postProcessAfterInitialization(factory, "kafkaListenerContainerFactory");
        assertThat(processed).isSameAs(factory);
    }

    /**
     * 未受信 topic 的租户 / 用户消息头不能进入请求上下文（会驱动 MyBatis 租户改写）；trace 仍然还原。
     */
    @Test
    void shouldIgnoreTenantAndUserHeadersFromUntrustedTopics() {
        ChaosKafkaRecordInterceptor<String, String> untrusted = new ChaosKafkaRecordInterceptor<>(
                null, false, "order-svc", "order-svc", Duration.ofHours(1), Duration.ofMinutes(1),
                ContextHeaderTrustPolicy.of(true, List.of("internal.*")));
        ConsumerRecord<String, String> record = record("msg-untrusted");
        try {
            assertThat(untrusted.intercept(record, kafkaConsumer)).isNotNull();
            assertThat(TraceContext.traceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
            assertThat(RequestContext.tenantId()).isEmpty();
            assertThat(RequestContext.userId()).isEmpty();
        } finally {
            untrusted.afterRecord(record, kafkaConsumer);
        }

        ChaosKafkaRecordInterceptor<String, String> trusted = new ChaosKafkaRecordInterceptor<>(
                null, false, "order-svc", "order-svc", Duration.ofHours(1), Duration.ofMinutes(1),
                ContextHeaderTrustPolicy.of(true, List.of("order.*")));
        try {
            assertThat(trusted.intercept(record, kafkaConsumer)).isNotNull();
            assertThat(RequestContext.tenantId()).isEqualTo("tenant-k");
        } finally {
            trusted.afterRecord(record, kafkaConsumer);
        }

        ChaosKafkaRecordInterceptor<String, String> disabled = new ChaosKafkaRecordInterceptor<>(
                null, false, "order-svc", "order-svc", Duration.ofHours(1), Duration.ofMinutes(1),
                ContextHeaderTrustPolicy.of(false, List.of("order.*")));
        try {
            assertThat(disabled.intercept(record, kafkaConsumer)).isNotNull();
            assertThat(RequestContext.tenantId()).isEmpty();
        } finally {
            disabled.afterRecord(record, kafkaConsumer);
        }
    }

    private static ConsumerRecord<String, String> record(String messageId) {
        ConsumerRecord<String, String> record = new ConsumerRecord<>("order.events", 0, 1L, messageId, "body");
        record.headers().add(MessageHeaders.MESSAGE_ID, messageId.getBytes(StandardCharsets.UTF_8));
        record.headers().add(ChaosHeaders.TRACE_ID,
                "4bf92f3577b34da6a3ce929d0e0e4736".getBytes(StandardCharsets.UTF_8));
        record.headers().add(ChaosHeaders.TENANT_ID, "tenant-k".getBytes(StandardCharsets.UTF_8));
        record.headers().add(ChaosHeaders.USER_ID, "u-99".getBytes(StandardCharsets.UTF_8));
        record.headers().add(ChaosHeaders.GRAY_TAG, "gray-blue".getBytes(StandardCharsets.UTF_8));
        return record;
    }

    /**
     * 同一应用内两个 groupId 订阅同一 topic 时，一个消费完成不能让另一个跳过消息。
     */
    @Test
    void shouldIsolateIdempotencyByListenerGroup() {
        ChaosKafkaRecordInterceptor<String, String> interceptor = new ChaosKafkaRecordInterceptor<>(
                new com.chaos.core.idempotent.support.InMemoryIdempotentRepository(100), true, "app", "app",
                Duration.ofHours(1), Duration.ofMinutes(1));
        try {
            for (String group : new String[] {"points", "search"}) {
                KafkaUtils.setConsumerGroupId(group);
                ConsumerRecord<String, String> record = record("evt-shared");
                assertThat(interceptor.intercept(record, null)).isNotNull();
                interceptor.success(record, null);
                interceptor.afterRecord(record, null);
                assertThat(interceptor.intercept(record, null)).isNull();
            }
        } finally {
            KafkaUtils.clearConsumerGroupId();
        }
    }
}
