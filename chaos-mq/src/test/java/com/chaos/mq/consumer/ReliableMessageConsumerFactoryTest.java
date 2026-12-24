package com.chaos.mq.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.mq.MessageEnvelope;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link ReliableMessageConsumerFactory} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ReliableMessageConsumerFactoryTest {

    @Test
    void shouldRestoreContextAndSkipDuplicateMessage() {
        ReliableMessageConsumerFactory factory = new ReliableMessageConsumerFactory(
                new InMemoryIdempotentRepository(), true, "order-service", "order-service",
                Duration.ofHours(1), Duration.ofMinutes(1), ContextHeaderTrustPolicy.trustAll());
        List<String> tenants = new ArrayList<>();
        MessageConsumer<String> consumer = factory.wrap(message -> tenants.add(RequestContext.tenantId()));
        MessageEnvelope<String> message = new MessageEnvelope<>("msg-1", "order.paid", null, "body",
                Map.of(ChaosHeaders.TENANT_ID, "tenant-a"), null);

        consumer.consume(message);
        consumer.consume(message);

        assertThat(tenants).containsExactly("tenant-a");
        assertThat(RequestContext.current()).isEmpty();
    }

    @Test
    void shouldFailWhenIdempotentRequiredButRepositoryMissing() {
        ReliableMessageConsumerFactory factory = new ReliableMessageConsumerFactory(
                null, true, "order-service", "order-service", Duration.ofHours(1), Duration.ofMinutes(1));

        assertThatThrownBy(() -> factory.wrap(message -> { }))
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("IdempotentRepository");
    }

    @Test
    void shouldConsumeEveryDeliveryWhenIdempotentDisabled() {
        ReliableMessageConsumerFactory factory = new ReliableMessageConsumerFactory(
                null, false, "", "order-service", Duration.ofHours(1), Duration.ofMinutes(1));
        List<String> consumed = new ArrayList<>();
        MessageConsumer<String> consumer = factory.wrap(message -> consumed.add(message.messageId()));
        MessageEnvelope<String> message = new MessageEnvelope<>("msg-1", "order.paid", null, "body", Map.of(), null);

        consumer.consume(message);
        consumer.consume(message);

        assertThat(consumed).hasSize(2);
        assertThat(factory.idempotentEnabled()).isFalse();
    }
}
