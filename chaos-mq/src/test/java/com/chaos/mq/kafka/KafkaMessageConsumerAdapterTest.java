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
    void shouldFallBackToPartitionOffsetWhenMessageIdHeaderMissing() {
        ConsumerRecord<String, String> record = new ConsumerRecord<>("order.paid", 0, 10L, "key-1", "body");
        ConsumerRecord<String, String> sameKey = new ConsumerRecord<>("order.paid", 0, 11L, "key-1", "body-2");
        ConsumerRecord<String, String> noKey = new ConsumerRecord<>("order.paid", 3, 7L, null, "body-3");

        MessageEnvelope<String> envelope = KafkaMessageConsumerAdapter.toEnvelope(record);

        // record key 是分区 / 顺序键，同 key 的不同消息必须得到不同的消息 ID，key 为空时也要能消费。
        assertThat(envelope.messageId()).isEqualTo("kafka:order.paid-0@10");
        assertThat(KafkaMessageConsumerAdapter.toEnvelope(sameKey).messageId()).isEqualTo("kafka:order.paid-0@11");
        assertThat(KafkaMessageConsumerAdapter.toEnvelope(noKey).messageId()).isEqualTo("kafka:order.paid-3@7");
        assertThat(envelope.tag()).isNull();
        assertThat(envelope.createdAt()).isBeforeOrEqualTo(Instant.now());
    }
}
