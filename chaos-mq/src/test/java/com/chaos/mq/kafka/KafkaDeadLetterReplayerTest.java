package com.chaos.mq.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.mq.MessageHeaders;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.support.KafkaUtils;

/**
 * {@link KafkaDeadLetterReplayer} 单元测试。
 */
class KafkaDeadLetterReplayerTest {

    private static final String DLT = "orders.DLT";

    private static final TopicPartition PARTITION = new TopicPartition(DLT, 0);

    private final Map<TopicPartition, OffsetAndMetadata> committed = new HashMap<>();

    private final List<ProducerRecord<byte[], byte[]>> sent = new ArrayList<>();

    private int failAt = -1;

    private final KafkaDeadLetterReplayer replayer =
            new KafkaDeadLetterReplayer(this::consumer, this::producer, ".DLT");

    @Test
    void shouldReplayToOriginalTopicAndResumeFromProgress() {
        assertThat(replayer.pending(DLT)).containsEntry(0, 3L);
        assertThat(replayer.replay(DLT, 2)).isEqualTo(2);
        assertThat(replayer.pending(DLT)).containsEntry(0, 1L);
        assertThat(replayer.replay(DLT, 10)).isEqualTo(1);
        assertThat(replayer.replay(DLT, 10)).isZero();

        assertThat(sent).extracting(record -> new String(record.value(), StandardCharsets.UTF_8))
                .containsExactly("v0", "v1", "v2");
        ProducerRecord<byte[], byte[]> first = sent.get(0);
        assertThat(first.topic()).isEqualTo("orders");
        assertThat(first.headers().lastHeader(MessageHeaders.MESSAGE_ID).value()).isEqualTo("m0".getBytes());
        assertThat(first.headers().lastHeader(MessageHeaders.REPLAY_TARGET_GROUP).value()).isEqualTo("points".getBytes());
        assertThat(first.headers()).noneMatch(header -> header.key().startsWith("kafka_dlt-"));
    }

    @Test
    void shouldStopAtFailedMessageWithoutLosingIt() {
        failAt = 1;
        assertThatThrownBy(() -> replayer.replay(DLT, 10)).isInstanceOf(IllegalStateException.class);
        assertThat(committed.get(PARTITION).offset()).isEqualTo(1L);
        failAt = -1;
        assertThat(replayer.replay(DLT, 10)).isEqualTo(2);
    }

    @Test
    void shouldRejectNonDeadLetterTopic() {
        assertThatThrownBy(() -> replayer.replay("orders", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> replayer.pending(".DLT")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void replayedMessageShouldOnlyReachFailedGroup() {
        ChaosKafkaRecordInterceptor<String, String> interceptor =
                new ChaosKafkaRecordInterceptor<>(null, false, "app", "app", null, null);
        ConsumerRecord<String, String> record = new ConsumerRecord<>("orders", 0, 9L, "k", "v");
        record.headers().add(MessageHeaders.REPLAY_TARGET_GROUP, "points".getBytes(StandardCharsets.UTF_8));
        try {
            KafkaUtils.setConsumerGroupId("search");
            assertThat(interceptor.intercept(record, null)).isNull();
            KafkaUtils.setConsumerGroupId("points");
            assertThat(interceptor.intercept(record, null)).isSameAs(record);
            interceptor.afterRecord(record, null);
        } finally {
            KafkaUtils.clearConsumerGroupId();
        }
    }

    private MockConsumer<byte[], byte[]> consumer() {
        MockConsumer<byte[], byte[]> consumer = new MockConsumer<>(OffsetResetStrategy.EARLIEST) {
            @Override
            public synchronized void commitSync(Map<TopicPartition, OffsetAndMetadata> offsets) {
                committed.putAll(offsets);
            }

            @Override
            public synchronized Map<TopicPartition, OffsetAndMetadata> committed(java.util.Set<TopicPartition> partitions) {
                return new HashMap<>(committed);
            }
        };
        consumer.updatePartitions(DLT, List.of(new PartitionInfo(DLT, 0, null, null, null)));
        consumer.updateBeginningOffsets(Map.of(PARTITION, 0L));
        consumer.updateEndOffsets(Map.of(PARTITION, 3L));
        consumer.schedulePollTask(() -> {
            for (int i = 0; i < 3; i++) {
                ConsumerRecord<byte[], byte[]> record =
                        new ConsumerRecord<>(DLT, 0, i, ("k" + i).getBytes(), ("v" + i).getBytes());
                record.headers().add(MessageHeaders.MESSAGE_ID, ("m" + i).getBytes());
                record.headers().add(KafkaHeaders.DLT_ORIGINAL_TOPIC, "orders".getBytes());
                record.headers().add(KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP, "points".getBytes());
                record.headers().add(KafkaHeaders.DLT_EXCEPTION_MESSAGE, "boom".getBytes());
                consumer.addRecord(record);
            }
        });
        return consumer;
    }

    private MockProducer<byte[], byte[]> producer() {
        return new MockProducer<>(true, new ByteArraySerializer(), new ByteArraySerializer()) {
            @Override
            public synchronized Future<RecordMetadata> send(ProducerRecord<byte[], byte[]> record) {
                if (sent.size() == failAt) {
                    return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("broker down"));
                }
                sent.add(record);
                return super.send(record);
            }
        };
    }
}
