package com.chaos.mq.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.mq.MessageEnvelope;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Kafka 消费失败进入死信、再重放的完整链路：只有当初失败的消费组重新处理。
 */
@Testcontainers
class KafkaDeadLetterReplayIT {

    private static final String TOPIC = "order-created";

    @Container
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.0");

    private final InMemoryIdempotentRepository idempotent = new InMemoryIdempotentRepository(1_000);

    private final KafkaTemplate<String, Object> template = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(Map.of(
            ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
            ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
            ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class)));

    @Test
    void replayedDeadLetterShouldBeHandledOnlyByFailedGroup() throws Exception {
        String deadLetterTopic = TOPIC + ".DLT";
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(TOPIC, 2, (short) 1), new NewTopic(deadLetterTopic, 2, (short) 1)))
                    .all().get();
        }
        AtomicBoolean pointsBroken = new AtomicBoolean(true);
        List<String> points = new CopyOnWriteArrayList<>();
        List<String> search = new CopyOnWriteArrayList<>();
        List<Long> searchDeliveries = new CopyOnWriteArrayList<>();
        KafkaMessageListenerContainer<String, String> pointsContainer = listen("points", record -> {
            if (pointsBroken.get()) {
                throw new IllegalStateException("points database unavailable");
            }
            points.add(record.value());
        });
        KafkaMessageListenerContainer<String, String> searchContainer = listen("search", record -> {
            search.add(record.value());
            searchDeliveries.add(record.offset());
        });
        KafkaDeadLetterReplayer replayer = new KafkaDeadLetterReplayer(
                () -> new KafkaConsumer<>(Map.of(
                        ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                        ConsumerConfig.GROUP_ID_CONFIG, "app-dlt-replay",
                        ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false),
                        new ByteArrayDeserializer(), new ByteArrayDeserializer()),
                () -> new KafkaProducer<>(Map.of(
                        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()),
                        new ByteArraySerializer(), new ByteArraySerializer()),
                ".DLT");
        try {
            KafkaMessagePublisher publisher = new KafkaMessagePublisher(template);
            for (int i = 0; i < 3; i++) {
                publisher.publish(new MessageEnvelope<>("evt-" + i, TOPIC, "", "order-" + i, Map.of(), null));
            }
            await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
                assertThat(search).hasSize(3);
                assertThat(pending(replayer, deadLetterTopic)).isEqualTo(3);
            });
            assertThat(points).isEmpty();

            pointsBroken.set(false);
            // 清空幂等标记，证明其他消费组靠重放目标而不是幂等窗口跳过消息
            for (int i = 0; i < 3; i++) {
                idempotent.remove("mq:search:" + TOPIC + ":evt-" + i + ":done");
            }
            assertThat(replayer.replay(deadLetterTopic, 2)).isEqualTo(2);
            assertThat(pending(replayer, deadLetterTopic)).isEqualTo(1);
            assertThat(replayer.replay(deadLetterTopic, 10)).isEqualTo(1);
            assertThat(replayer.replay(deadLetterTopic, 10)).isZero();

            await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                    assertThat(points).containsExactlyInAnyOrder("order-0", "order-1", "order-2"));
            // 再发一条普通消息并等 search 收到，确保它已经越过全部重放消息
            publisher.publish(new MessageEnvelope<>("evt-last", TOPIC, "", "order-last", Map.of(), null));
            await().atMost(Duration.ofSeconds(60)).until(() -> search.contains("order-last"));
            assertThat(search).hasSize(4);
            assertThat(searchDeliveries).hasSize(4);
        } finally {
            pointsContainer.stop();
            searchContainer.stop();
        }
    }

    private static long pending(KafkaDeadLetterReplayer replayer, String topic) {
        return replayer.pending(topic).values().stream().mapToLong(Long::longValue).sum();
    }

    private KafkaMessageListenerContainer<String, String> listen(
            String group, java.util.function.Consumer<ConsumerRecord<String, String>> handler) {
        Map<String, Object> config = new HashMap<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, group,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class));
        ContainerProperties properties = new ContainerProperties(TOPIC);
        properties.setMessageListener((MessageListener<String, String>) handler::accept);
        KafkaMessageListenerContainer<String, String> container =
                new KafkaMessageListenerContainer<>(new DefaultKafkaConsumerFactory<>(config), properties);
        container.setRecordInterceptor(new ChaosKafkaRecordInterceptor<>(
                idempotent, true, "app", "app", Duration.ofHours(1), Duration.ofMinutes(1)));
        container.setCommonErrorHandler(
                ChaosKafkaErrorHandlers.create(template, 1L, Duration.ofMillis(50), true, ".DLT"));
        container.start();
        return container;
    }
}
