package com.chaos.mq.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.RequestContext;
import com.chaos.mq.MessageEnvelope;
import com.chaos.trace.TraceContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/**
 * 消费端上下文还原测试。
 */
class ContextRestoringMessageConsumerTest {

    private static final ThreadLocal<String> CUSTOM_THREAD_LOCAL = new ThreadLocal<>();

    static {
        ContextPropagation.register(new ConsumerTestAccessor());
    }

    private static final class ConsumerTestAccessor implements ContextAccessor<String> {
        @Override
        public String capture() {
            return CUSTOM_THREAD_LOCAL.get();
        }

        @Override
        public Scope restore(String snapshot) {
            String prev = CUSTOM_THREAD_LOCAL.get();
            CUSTOM_THREAD_LOCAL.set(snapshot);
            return () -> CUSTOM_THREAD_LOCAL.set(prev);
        }

        @Override
        public void clear() {
            CUSTOM_THREAD_LOCAL.remove();
        }
    }

    @AfterEach
    void tearDown() {
        CUSTOM_THREAD_LOCAL.remove();
        TraceContext.clear();
        MDC.clear();
    }

    /**
     * 未受信 topic 的租户 / 用户消息头不应还原，工厂包装时同样生效。
     */
    @Test
    void shouldNotRestoreTenantFromUntrustedTopic() {
        List<String> observed = new ArrayList<>();
        ReliableMessageConsumerFactory factory = new ReliableMessageConsumerFactory(null, false, "g", "app",
                null, null, ContextHeaderTrustPolicy.of(true, List.of("trusted.topic")));
        MessageConsumer<String> consumer = factory.withConsumerGroup("other").wrap(
                message -> observed.add(message.topic() + ":" + RequestContext.tenantId()));
        Map<String, String> headers = Map.of(ChaosHeaders.TENANT_ID, "tenant-x", ChaosHeaders.USER_ID, "u-1");

        consumer.consume(new MessageEnvelope<>("m-1", "external.topic", null, "body", headers, null));
        consumer.consume(new MessageEnvelope<>("m-2", "trusted.topic", null, "body", headers, null));

        assertThat(observed).containsExactly("external.topic:", "trusted.topic:tenant-x");
        assertThat(ContextHeaderTrustPolicy.trustAll().trusts("anything")).isTrue();
        // 4.4.0 起白名单为空表示不信任任何 topic
        assertThat(ContextHeaderTrustPolicy.of(true, List.of()).trusts("anything")).isFalse();
    }

    /**
     * 未指定信任策略时默认不还原租户 / 用户，trace 与灰度标签照常还原。
     */
    @Test
    void shouldNotRestoreTenantAndUserByDefault() {
        List<String> observed = new ArrayList<>();
        ContextRestoringMessageConsumer<String> consumer = new ContextRestoringMessageConsumer<>(message -> {
            observed.add(TraceContext.traceId());
            observed.add(RequestContext.tenantId());
            observed.add(RequestContext.userId());
            observed.add(RequestContext.grayTag());
        }, "order-service");

        consumer.consume(new MessageEnvelope<>("msg-1", "order.created", "", "payload", Map.of(
                ChaosHeaders.TRACE_ID, "4bf92f3577b34da6a3ce929d0e0e4736",
                ChaosHeaders.TENANT_ID, "tenant-a",
                ChaosHeaders.USER_ID, "10001",
                ChaosHeaders.GRAY_TAG, "canary-v2"
        ), null));

        assertThat(observed).containsExactly("4bf92f3577b34da6a3ce929d0e0e4736", "", "", "canary-v2");
    }

    /**
     * 消费期间应能读到消息头中的 trace 和租户，结束后清理。
     */
    @Test
    void shouldRestoreContextDuringConsumeAndClearAfterwards() {
        List<String> observed = new ArrayList<>();
        ContextRestoringMessageConsumer<String> consumer = new ContextRestoringMessageConsumer<>(message -> {
            observed.add(TraceContext.traceId());
            observed.add(RequestContext.tenantId());
            observed.add(RequestContext.userId());
            observed.add(RequestContext.grayTag());
        }, "order-service", ContextHeaderTrustPolicy.trustAll());

        consumer.consume(new MessageEnvelope<>("msg-1", "order.created", "", "payload", Map.of(
                ChaosHeaders.TRACE_ID, "4bf92f3577b34da6a3ce929d0e0e4736",
                ChaosHeaders.TENANT_ID, "tenant-a",
                ChaosHeaders.USER_ID, "10001",
                ChaosHeaders.GRAY_TAG, "canary-v2"
        ), null));

        assertThat(observed).containsExactly("4bf92f3577b34da6a3ce929d0e0e4736", "tenant-a", "10001", "canary-v2");
        assertThat(RequestContext.current()).isEmpty();
    }

    /**
     * 消费异常时也要恢复原上下文。
     */
    @Test
    void shouldRestoreContextWhenConsumeFails() {
        ContextRestoringMessageConsumer<String> consumer = new ContextRestoringMessageConsumer<>(message -> {
            throw new IllegalStateException("boom");
        }, "order-service");

        assertThatThrownBy(() -> consumer.consume(new MessageEnvelope<>("msg-2", "order.created", "", "payload",
                Map.of(ChaosHeaders.TENANT_ID, "tenant-b"), null)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(RequestContext.current()).isEmpty();
    }

    @Test
    void shouldClearAllRegisteredContextsWhileRestoringPreviousTraceContext() {
        MDC.put("listenerThreadId", "worker-1");
        ContextRestoringMessageConsumer<String> consumer = new ContextRestoringMessageConsumer<>(message -> {
            CUSTOM_THREAD_LOCAL.set("leaked-data-scope");
        }, "order-service");

        consumer.consume(new MessageEnvelope<>("msg-3", "order.created", "", "payload",
                Map.of(ChaosHeaders.TENANT_ID, "tenant-c"), null));

        assertThat(CUSTOM_THREAD_LOCAL.get()).isNull();
        assertThat(RequestContext.current()).isEmpty();
        assertThat(MDC.get("listenerThreadId")).isEqualTo("worker-1");
    }

    /**
     * 白名单为空即不信任任何 topic；只有显式的 * 才算信任全部 topic。
     */
    @Test
    void trustPolicyShouldTrustNothingByDefaultAndReportWildcard() {
        assertThat(ContextHeaderTrustPolicy.of(true, java.util.List.of(" ")).trusts("order.created")).isFalse();
        assertThat(ContextHeaderTrustPolicy.of(true, null).trusts("order.created")).isFalse();
        assertThat(ContextHeaderTrustPolicy.of(true, java.util.List.of("*")).trusts("order.created")).isTrue();
        assertThat(ContextHeaderTrustPolicy.trustAll().trustsEveryTopic()).isTrue();
        assertThat(ContextHeaderTrustPolicy.of(true, java.util.List.of("*")).trustsEveryTopic()).isTrue();
        assertThat(ContextHeaderTrustPolicy.of(true, java.util.List.of(" ")).trustsEveryTopic()).isFalse();
        assertThat(ContextHeaderTrustPolicy.of(true, java.util.List.of("order.*")).trustsEveryTopic()).isFalse();
        assertThat(ContextHeaderTrustPolicy.of(false, java.util.List.of("*")).trustsEveryTopic()).isFalse();
    }
}
