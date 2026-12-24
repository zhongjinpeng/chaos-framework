package com.chaos.mq.kafka;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.MessagePublishException;
import com.chaos.mq.MessagePublisher;
import com.chaos.mq.RawJsonPayload;
import com.chaos.mq.context.ContextHeaderSigner;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

/**
 * 基于 KafkaTemplate 的消息发布器。
 *
 * <p>{@code KafkaTemplate#send} 是异步的，丢弃返回的 future 会让 broker 不可用时 outbox 仍被标记为 SENT。
 * 因此这里同步等待 broker 确认，失败或超时抛出 {@link MessagePublishException}，由调用方决定重试。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class KafkaMessagePublisher implements MessagePublisher {

    /**
     * 默认发送确认超时时间。
     */
    public static final Duration DEFAULT_SEND_TIMEOUT = Duration.ofSeconds(10);

    private final KafkaTemplate<String, Object> kafkaTemplate;

    /**
     * Spring Kafka Jackson 3 序列化器 {@code JacksonJsonSerializer} 类名；Jackson 在本模块是可选依赖，按类名识别避免提前加载。
     */
    private static final String JACKSON_JSON_SERIALIZER_CLASS =
            "org.springframework.kafka.support.serializer.JacksonJsonSerializer";

    /**
     * Spring Kafka 已废弃的 Jackson 2 序列化器 {@code JsonSerializer} 类名，仍在使用它的应用同样需要识别。
     */
    private static final String LEGACY_JSON_SERIALIZER_CLASS = "org.springframework.kafka.support.serializer.JsonSerializer";

    /**
     * {@code JacksonJsonSerializer.ADD_TYPE_INFO_HEADERS} 配置键（两代序列化器共用）。
     */
    private static final String ADD_TYPE_INFO_HEADERS = "spring.json.add.type.headers";

    private final Duration sendTimeout;

    private volatile ContextHeaderSigner contextHeaderSigner;

    private volatile RawJsonMode rawJsonMode;

    /**
     * 创建默认 10 秒确认超时的 Kafka 消息发布器。
     */
    public KafkaMessagePublisher(KafkaTemplate<String, Object> kafkaTemplate) {
        this(kafkaTemplate, DEFAULT_SEND_TIMEOUT);
    }

    /**
     * 创建指定确认超时的 Kafka 消息发布器。
     *
     * @param kafkaTemplate Kafka 模板
     * @param sendTimeout 等待 broker 确认的最长时间
     */
    public KafkaMessagePublisher(KafkaTemplate<String, Object> kafkaTemplate, Duration sendTimeout) {
        this.kafkaTemplate = Objects.requireNonNull(kafkaTemplate, "kafkaTemplate must not be null");
        this.sendTimeout = sendTimeout == null || sendTimeout.isNegative() || sendTimeout.isZero()
                ? DEFAULT_SEND_TIMEOUT
                : sendTimeout;
    }

    /**
     * 设置上下文消息头签名器：发布时给消息头里的租户 / 用户签名，消费端验签通过才还原。
     *
     * <p>消息已带签名（outbox 写入时已签）时保持原签名。</p>
     *
     * @param contextHeaderSigner 签名器；为 {@code null} 时不签名
     * @return 当前发布器
     * @since 4.4.0
     */
    public KafkaMessagePublisher setContextHeaderSigner(ContextHeaderSigner contextHeaderSigner) {
        this.contextHeaderSigner = contextHeaderSigner;
        return this;
    }

    /**
     * 发布消息到 Kafka topic，并等待 broker 确认。
     *
     * <p>record key 为顺序键（{@link MessageHeaders#ORDERING_KEY}），未设置时为 messageId。</p>
     *
     * <p>{@link RawJsonPayload} 载荷（outbox 中载荷类在本实例不可加载）按生产者 value 序列化器写出：
     * {@code StringSerializer} 发送 JSON 文本，{@code ByteArraySerializer} 发送 UTF-8 字节，关闭类型头的
     * {@code JsonSerializer} 原样写出 JSON；开启类型头的 {@code JsonSerializer} 会把类型头写成
     * {@code RawJsonPayload}，消费端无法反序列化，因此本次发送失败并按重试处理，交给能加载载荷类的实例发送。</p>
     *
     * @throws MessagePublishException 发送失败、超时或线程被中断
     */
    @Override
    public void publish(MessageEnvelope<?> message) {
        ContextHeaderSigner signer = contextHeaderSigner;
        MessageEnvelope<?> tracedMessage = signer == null
                ? message.withTraceHeaders()
                : signer.sign(message.withTraceHeaders());
        String orderingKey = tracedMessage.orderingKey();
        ProducerRecord<String, Object> record = new ProducerRecord<>(
                tracedMessage.topic(),
                orderingKey == null ? tracedMessage.messageId() : orderingKey,
                recordValue(tracedMessage)
        );
        tracedMessage.headers().forEach((name, value) -> addHeader(record, name, value));
        // 与 RocketMQ 适配器保持一致，消费端统一从 message-id 头读取消息 ID。
        addHeader(record, MessageHeaders.MESSAGE_ID, tracedMessage.messageId());
        if (tracedMessage.tag() != null && !tracedMessage.tag().isBlank()) {
            addHeader(record, MessageHeaders.MESSAGE_TAG, tracedMessage.tag());
        }
        try {
            kafkaTemplate.send(record).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new MessagePublishException("Kafka send interrupted, messageId=" + tracedMessage.messageId(), ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            throw new MessagePublishException("Kafka send failed, messageId=" + tracedMessage.messageId()
                    + ": " + cause.getMessage(), cause);
        } catch (TimeoutException ex) {
            throw new MessagePublishException("Kafka send timeout after " + sendTimeout.toMillis()
                    + "ms, messageId=" + tracedMessage.messageId(), ex);
        } catch (RuntimeException ex) {
            // 序列化失败、元数据获取超时等会在 send 调用时同步抛出。
            throw new MessagePublishException("Kafka send failed, messageId=" + tracedMessage.messageId()
                    + ": " + ex.getMessage(), ex);
        }
    }

    private Object recordValue(MessageEnvelope<?> message) {
        if (!(message.payload() instanceof RawJsonPayload raw)) {
            return message.payload();
        }
        RawJsonMode mode = rawJsonMode;
        if (mode == null) {
            mode = resolveRawJsonMode(kafkaTemplate);
            rawJsonMode = mode;
        }
        return switch (mode) {
            case STRING -> raw.json();
            case BYTES -> raw.json().getBytes(StandardCharsets.UTF_8);
            case RAW -> raw;
            case REJECT -> throw new MessagePublishException("Kafka JsonSerializer adds type headers, raw JSON payload "
                    + "of unloadable type cannot be sent with a correct type header, messageId=" + message.messageId()
                    + ", payloadType=" + message.headers().get(MessageHeaders.PAYLOAD_TYPE));
        };
    }

    /**
     * 按生产者 value 序列化器决定 {@link RawJsonPayload} 的写出方式；无法识别时保持原样交给序列化器。
     */
    static RawJsonMode resolveRawJsonMode(KafkaTemplate<String, Object> template) {
        ProducerFactory<String, Object> producerFactory;
        try {
            producerFactory = template.getProducerFactory();
        } catch (RuntimeException ex) {
            return RawJsonMode.RAW;
        }
        if (producerFactory == null) {
            return RawJsonMode.RAW;
        }
        Map<String, Object> configs = configurationProperties(producerFactory);
        Serializer<?> serializer = valueSerializer(producerFactory);
        if (serializer != null) {
            return modeOf(serializer.getClass(), serializer, configs);
        }
        Object configured = configs.get(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG);
        Class<?> type = null;
        if (configured instanceof Class<?> configuredClass) {
            type = configuredClass;
        } else if (configured instanceof String className && !className.isBlank()) {
            try {
                type = Class.forName(className.trim(), false, KafkaMessagePublisher.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError ex) {
                return RawJsonMode.RAW;
            }
        }
        return type == null ? RawJsonMode.RAW : modeOf(type, null, configs);
    }

    private static RawJsonMode modeOf(Class<?> type, Serializer<?> instance, Map<String, Object> configs) {
        if (StringSerializer.class.isAssignableFrom(type)) {
            return RawJsonMode.STRING;
        }
        if (ByteArraySerializer.class.isAssignableFrom(type)) {
            return RawJsonMode.BYTES;
        }
        if (!isJsonSerializer(type)) {
            return RawJsonMode.RAW;
        }
        boolean addTypeInfo = instance != null
                ? JsonSerializerSupport.isAddTypeInfo(instance)
                : !"false".equalsIgnoreCase(String.valueOf(configs.getOrDefault(ADD_TYPE_INFO_HEADERS, "true")).trim());
        return addTypeInfo ? RawJsonMode.REJECT : RawJsonMode.RAW;
    }

    private static boolean isJsonSerializer(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            String name = current.getName();
            if (JACKSON_JSON_SERIALIZER_CLASS.equals(name) || LEGACY_JSON_SERIALIZER_CLASS.equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static Serializer<?> valueSerializer(ProducerFactory<String, Object> producerFactory) {
        try {
            Supplier<? extends Serializer<?>> supplier = producerFactory.getValueSerializerSupplier();
            return supplier == null ? null : supplier.get();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Map<String, Object> configurationProperties(ProducerFactory<String, Object> producerFactory) {
        try {
            Map<String, Object> configs = producerFactory.getConfigurationProperties();
            return configs == null ? Map.of() : configs;
        } catch (RuntimeException ex) {
            return Map.of();
        }
    }

    /**
     * {@link RawJsonPayload} 的写出方式。
     */
    enum RawJsonMode {
        /** 发送 JSON 文本（StringSerializer）。 */
        STRING,
        /** 发送 UTF-8 字节（ByteArraySerializer）。 */
        BYTES,
        /** 原样交给序列化器（关闭类型头的 JsonSerializer 或无法识别的序列化器）。 */
        RAW,
        /** 拒绝发送并按失败重试（开启类型头的 JsonSerializer）。 */
        REJECT
    }

    /**
     * 只在确认序列化器是 Spring Kafka JSON 序列化器（对应 Jackson 版本必然存在）时才加载对应类。
     */
    private static final class JsonSerializerSupport {

        private JsonSerializerSupport() {
        }

        static boolean isAddTypeInfo(Serializer<?> serializer) {
            if (isA(serializer.getClass(), JACKSON_JSON_SERIALIZER_CLASS)) {
                return ((JacksonJsonSerializer<?>) serializer).isAddTypeInfo();
            }
            return LegacyJsonSerializerSupport.isAddTypeInfo(serializer);
        }

        private static boolean isA(Class<?> type, String className) {
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                if (className.equals(current.getName())) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * 已废弃的 Jackson 2 {@code JsonSerializer}：业务配置里仍可能在用，但框架不在编译期引用这个将被删除的类，
     * 通过反射读取它的 {@code isAddTypeInfo()}。读取失败时按开启处理，宁可拒绝发送也不写出带类型头的消息。
     */
    private static final class LegacyJsonSerializerSupport {

        private LegacyJsonSerializerSupport() {
        }

        static boolean isAddTypeInfo(Serializer<?> serializer) {
            try {
                Object value = serializer.getClass().getMethod("isAddTypeInfo").invoke(serializer);
                return !Boolean.FALSE.equals(value);
            } catch (ReflectiveOperationException | RuntimeException ex) {
                return true;
            }
        }
    }

    private static void addHeader(ProducerRecord<String, Object> record, String name, String value) {
        if (value == null) {
            return;
        }
        record.headers().remove(name);
        record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
