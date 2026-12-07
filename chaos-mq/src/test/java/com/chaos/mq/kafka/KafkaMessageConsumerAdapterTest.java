package com.chaos.mq.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

/**
 * {@link KafkaMessageConsumerAdapter} 单元测试：验证与发布端头部约定一致。
 *
 * @author Michael
 * @since 1.0.0
 */
class KafkaMessageConsumerAdapterTest {

    @Test
    void shouldRestoreEnvelopeFromPublisherHeaders() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>("order.paid", 0, 10L, "key-1", "body");
        record.headers().add(MessageHeaders.MESSAGE_ID, "msg-1".getBytes(StandardCharsets.UTF_8));
        record.headers().add(MessageHeaders.MESSAGE_TAG, "vip".getBytes(StandardCharsets.UTF_8));
        record.headers().add(ChaosHeaders.TENANT_ID, "tenant-a".getBytes(StandardCharsets.UTF_8));
        List<MessageEnvelope<String>> received = new ArrayList<>();

        new KafkaMessageConsumerAdapter<String>(received::add).onMessage(record);

        MessageEnvelope<String> envelope = received.get(0);
        assertThat(envelope.messageId()).isEqualTo("msg-1");
        assertThat(envelope.topic()).isEqualTo("order.paid");
        assertThat(envelope.tag()).isEqualTo("vip");
        assertThat(envelope.payload()).isEqualTo("body");
        assertThat(envelope.headers()).containsEntry(ChaosHeaders.TENANT_ID, "tenant-a")
                .doesNotContainKeys(MessageHeaders.MESSAGE_ID, MessageHeaders.MESSAGE_TAG);
    }

    @Test
    void shouldFallBackToRecordKeyWhenMessageIdHeaderMissing() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>("order.paid", 0, 10L, "key-1", "body");

        MessageEnvelope<String> envelope = KafkaMessageConsumerAdapter.toEnvelope(record);

        assertThat(envelope.messageId()).isEqualTo("key-1");
        assertThat(envelope.tag()).isNull();
        assertThat(envelope.createdAt()).isBeforeOrEqualTo(Instant.now());
    }
}
