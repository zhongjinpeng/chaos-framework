package com.chaos.mq.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.mq.MessageEnvelope;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/**
 * 真实 Kafka 上的发布与消费：发布端写入的消息 ID、标签与租户头，消费端适配器能完整还原。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class KafkaRoundTripIT {

    @Container
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.2");

    @Test
    void publishedEnvelopeShouldBeRestoredByConsumerAdapter() {
        Map<String, Object> producerConfig = Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        KafkaTemplate<String, Object> kafkaTemplate = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(producerConfig));
        Map<String, Object> consumerConfig = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-group",
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<MessageEnvelope<String>> received = new CopyOnWriteArrayList<>();
        ContainerProperties containerProperties = new ContainerProperties("order-paid");
        containerProperties.setMessageListener(new KafkaMessageConsumerAdapter<String>(received::add));
        KafkaMessageListenerContainer<String, String> container = new KafkaMessageListenerContainer<>(
                new DefaultKafkaConsumerFactory<>(consumerConfig), containerProperties);
        container.start();
        try {
            RequestContext.setTenantId("tenant-a");
            new KafkaMessagePublisher(kafkaTemplate).publish(
                    new MessageEnvelope<>("msg-1", "order-paid", "vip", "{\"orderNo\":\"A1\"}", Map.of(), null));
            RequestContext.clear();

            await().atMost(Duration.ofSeconds(60)).until(() -> !received.isEmpty());
            MessageEnvelope<String> envelope = received.getFirst();
            assertThat(envelope.messageId()).isEqualTo("msg-1");
            assertThat(envelope.tag()).isEqualTo("vip");
            assertThat(envelope.payload()).isEqualTo("{\"orderNo\":\"A1\"}");
            assertThat(envelope.headers()).containsEntry(ChaosHeaders.TENANT_ID, "tenant-a");
        } finally {
            container.stop();
        }
    }
}
