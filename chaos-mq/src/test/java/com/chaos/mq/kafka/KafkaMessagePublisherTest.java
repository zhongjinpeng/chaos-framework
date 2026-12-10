package com.chaos.mq.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.MessagePublishException;
import com.chaos.mq.RawJsonPayload;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.SendResult;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

/**
 * Kafka 发布器发送确认测试。
 */
class KafkaMessagePublisherTest {

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);

    /**
     * broker 返回失败时必须抛出异常，不能让 outbox 标记为 SENT。
     */
    @Test
    void shouldThrowWhenBrokerRejectsMessage() {
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));
        KafkaMessagePublisher publisher = new KafkaMessagePublisher(kafkaTemplate);

        assertThatThrownBy(() -> publisher.publish(envelope()))
                .isInstanceOf(MessagePublishException.class)
                .hasMessageContaining("broker down");
    }

    /**
     * 线程中断、同步抛异常以及超时配置非法分支应正确处理。
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldHandleInterruptSyncFailureAndInvalidTimeouts() throws Exception {
        CompletableFuture<SendResult<String, Object>> interruptedFuture = mock(CompletableFuture.class);
        when(interruptedFuture.get(any(Long.class), any(TimeUnit.class)))
                .thenThrow(new InterruptedException("interrupted"));
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(interruptedFuture);
        KafkaMessagePublisher publisher = new KafkaMessagePublisher(kafkaTemplate, Duration.ZERO);

        try {
            assertThatThrownBy(() -> publisher.publish(envelope()))
                    .isInstanceOf(MessagePublishException.class)
                    .hasMessageContaining("interrupted");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }

        when(kafkaTemplate.send(any(ProducerRecord.class))).thenThrow(new IllegalArgumentException("bad serializer"));
        assertThatThrownBy(() -> new KafkaMessagePublisher(kafkaTemplate, Duration.ofSeconds(-1)).publish(envelope()))
                .isInstanceOf(MessagePublishException.class)
                .hasMessageContaining("bad serializer");

        CompletableFuture<SendResult<String, Object>> nullCauseFuture = mock(CompletableFuture.class);
        when(nullCauseFuture.get(any(Long.class), any(TimeUnit.class)))
                .thenThrow(new ExecutionException("exec", null) {});
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(nullCauseFuture);
        assertThatThrownBy(() -> new KafkaMessagePublisher(kafkaTemplate, null).publish(envelope()))
                .isInstanceOf(MessagePublishException.class);
    }

    /**
     * broker 未在超时时间内确认时应抛出异常。
     */
    @Test
    void shouldThrowWhenSendTimesOut() {
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(new CompletableFuture<>());
        KafkaMessagePublisher publisher = new KafkaMessagePublisher(kafkaTemplate, Duration.ofMillis(20));

        assertThatThrownBy(() -> publisher.publish(envelope()))
                .isInstanceOf(MessagePublishException.class)
                .hasMessageContaining("timeout");
    }

    /**
     * 发送成功时应携带 message-id 和 message-tag 头，并忽略空白 tag 与 null header。
     */
    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void shouldWriteMessageIdHeaderAndFilterBlankTagOrNullHeader() {
        ArgumentCaptor<ProducerRecord> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        when(kafkaTemplate.send(captor.capture()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        KafkaMessagePublisher publisher = new KafkaMessagePublisher(kafkaTemplate);

        publisher.publish(envelope());

        ProducerRecord<String, Object> record = captor.getValue();
        assertThat(new String(record.headers().lastHeader(MessageHeaders.MESSAGE_ID).value(), StandardCharsets.UTF_8))
                .isEqualTo("msg-1");
        assertThat(new String(record.headers().lastHeader(MessageHeaders.MESSAGE_TAG).value(), StandardCharsets.UTF_8))
                .isEqualTo("created");
        assertThat(record.key()).isEqualTo("msg-1");

        Map<String, String> headers = Map.of("custom", "v1");
        publisher.publish(new MessageEnvelope<>("msg-2", "order.created", "  ", "payload", headers, null));
        ProducerRecord<String, Object> second = captor.getAllValues().get(1);
        assertThat(second.headers().lastHeader(MessageHeaders.MESSAGE_TAG)).isNull();
        assertThat(new String(second.headers().lastHeader("custom").value(), StandardCharsets.UTF_8)).isEqualTo("v1");
        publisher.publish(new MessageEnvelope<>("msg-3", "order.created", null, "payload", Map.of(), null));
        ProducerRecord<String, Object> third = captor.getAllValues().get(2);
        assertThat(third.headers().lastHeader(MessageHeaders.MESSAGE_TAG)).isNull();
    }

    /**
     * 带顺序键的消息应以顺序键作为 record key，保证同一业务键落到同一分区；未设置时仍使用 messageId。
     */
    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void shouldUseOrderingKeyAsRecordKey() {
        ArgumentCaptor<ProducerRecord> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        when(kafkaTemplate.send(captor.capture()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        KafkaMessagePublisher publisher = new KafkaMessagePublisher(kafkaTemplate);

        publisher.publish(envelope().withOrderingKey("ORD-1"));
        publisher.publish(new MessageEnvelope<>("msg-2", "order.created", null, "payload",
                Map.of(MessageHeaders.ORDERING_KEY, "  "), null));

        assertThat(captor.getAllValues().get(0).key()).isEqualTo("ORD-1");
        assertThat(new String(((ProducerRecord<String, Object>) captor.getAllValues().get(0)).headers()
                .lastHeader(MessageHeaders.ORDERING_KEY).value(), StandardCharsets.UTF_8)).isEqualTo("ORD-1");
        assertThat(captor.getAllValues().get(1).key()).isEqualTo("msg-2");
    }

    /**
     * RawJsonPayload 按 value 序列化器写出：StringSerializer 发 JSON 文本，ByteArraySerializer 发 UTF-8 字节，
     * 关闭类型头的 JacksonJsonSerializer 原样写出 JSON；开启类型头的 JacksonJsonSerializer 拒绝发送（避免写入错误的 __TypeId__）。
     */
    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void shouldSendRawJsonPayloadAccordingToValueSerializer() {
        String json = "{\"orderNo\":\"ORD-1\"}";
        MessageEnvelope<RawJsonPayload> raw = new MessageEnvelope<>("raw-1", "order.created", null,
                new RawJsonPayload(json), Map.of(MessageHeaders.PAYLOAD_TYPE, "com.example.Deleted"), null);

        // StringSerializer：Boot 默认按配置类名注册
        ArgumentCaptor<ProducerRecord> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        KafkaTemplate<String, Object> stringTemplate = template(new DefaultKafkaProducerFactory<>(Map.of(
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName())));
        when(stringTemplate.send(captor.capture()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        new KafkaMessagePublisher(stringTemplate).publish(raw);
        Object stringValue = captor.getValue().value();
        assertThat(stringValue).isEqualTo(json);
        try (StringSerializer serializer = new StringSerializer()) {
            assertThat(serializer.serialize("order.created", (String) stringValue))
                    .isEqualTo(json.getBytes(StandardCharsets.UTF_8));
        }

        assertThat(KafkaMessagePublisher.resolveRawJsonMode(template(new DefaultKafkaProducerFactory<>(Map.of(),
                null, (Serializer) new ByteArraySerializer())))).isEqualTo(KafkaMessagePublisher.RawJsonMode.BYTES);
        assertThat(KafkaMessagePublisher.resolveRawJsonMode(template(new DefaultKafkaProducerFactory<>(Map.of(
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class)))))
                .isEqualTo(KafkaMessagePublisher.RawJsonMode.STRING);

        // JacksonJsonSerializer 关闭类型头：原样交给序列化器，写出原始 JSON 且没有类型头
        JacksonJsonSerializer<Object> noTypeInfo = new JacksonJsonSerializer<>().noTypeInfo();
        assertThat(KafkaMessagePublisher.resolveRawJsonMode(template(new DefaultKafkaProducerFactory<>(Map.of(),
                null, noTypeInfo)))).isEqualTo(KafkaMessagePublisher.RawJsonMode.RAW);
        RecordHeaders headers = new RecordHeaders();
        assertThat(new String(noTypeInfo.serialize("order.created", headers, new RawJsonPayload(json)),
                StandardCharsets.UTF_8)).isEqualTo(json);
        assertThat(headers.lastHeader("__TypeId__")).isNull();
        assertThat(KafkaMessagePublisher.resolveRawJsonMode(template(new DefaultKafkaProducerFactory<>(Map.of(
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class,
                JacksonJsonSerializer.ADD_TYPE_INFO_HEADERS, false)))))
                .isEqualTo(KafkaMessagePublisher.RawJsonMode.RAW);

        // JacksonJsonSerializer 开启类型头（默认）：拒绝发送，按失败重试
        KafkaTemplate<String, Object> jsonTemplate = template(new DefaultKafkaProducerFactory<>(Map.of(),
                null, new JacksonJsonSerializer<>()));
        assertThatThrownBy(() -> new KafkaMessagePublisher(jsonTemplate).publish(raw))
                .isInstanceOf(MessagePublishException.class)
                .hasMessageContaining("raw-1")
                .hasMessageContaining("com.example.Deleted");
        assertThat(KafkaMessagePublisher.resolveRawJsonMode(template(new DefaultKafkaProducerFactory<>(Map.of(
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class.getName())))))
                .isEqualTo(KafkaMessagePublisher.RawJsonMode.REJECT);

        // 无法识别的生产者工厂（如 mock）：保持原样
        assertThat(KafkaMessagePublisher.resolveRawJsonMode(kafkaTemplate))
                .isEqualTo(KafkaMessagePublisher.RawJsonMode.RAW);
    }

    /**
     * 业务配置里仍在用已废弃的 Jackson 2 {@code JsonSerializer} 时同样要识别：框架通过反射读取类型头开关，
     * 这里必须直接引用该类才能覆盖兼容逻辑。
     */
    @Test
    @SuppressWarnings({"removal", "unchecked", "rawtypes"})
    void shouldStillRecognizeDeprecatedJsonSerializer() {
        assertThat(KafkaMessagePublisher.resolveRawJsonMode(template(new DefaultKafkaProducerFactory<>(Map.of(),
                null, (Serializer) new org.springframework.kafka.support.serializer.JsonSerializer<>().noTypeInfo()))))
                .isEqualTo(KafkaMessagePublisher.RawJsonMode.RAW);
        assertThat(KafkaMessagePublisher.resolveRawJsonMode(template(new DefaultKafkaProducerFactory<>(Map.of(),
                null, (Serializer) new org.springframework.kafka.support.serializer.JsonSerializer<>()))))
                .isEqualTo(KafkaMessagePublisher.RawJsonMode.REJECT);
        assertThat(KafkaMessagePublisher.resolveRawJsonMode(template(new DefaultKafkaProducerFactory<>(Map.of(
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG,
                org.springframework.kafka.support.serializer.JsonSerializer.class.getName())))))
                .isEqualTo(KafkaMessagePublisher.RawJsonMode.REJECT);
    }

    @SuppressWarnings("unchecked")
    private static KafkaTemplate<String, Object> template(ProducerFactory<String, Object> producerFactory) {
        KafkaTemplate<String, Object> template = mock(KafkaTemplate.class);
        when(template.getProducerFactory()).thenReturn(producerFactory);
        return template;
    }

    private static MessageEnvelope<String> envelope() {
        return new MessageEnvelope<>("msg-1", "order.created", "created", "payload", Map.of(), null);
    }
}
