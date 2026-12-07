package com.chaos.mq.kafka;

import com.chaos.core.exception.BizException;
import java.time.Duration;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Kafka 消费端重试与死信队列（DLT）错误处理器工厂。
 *
 * <p>重试耗尽后，若启用死信转发且存在 {@link KafkaOperations}，自动投递至 {@code <topic><deadLetterSuffix>}；
 * {@link BizException} 与 {@link IllegalArgumentException} 默认不重试，直接进入恢复逻辑。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ChaosKafkaErrorHandlers {

    private static final Logger log = LoggerFactory.getLogger(ChaosKafkaErrorHandlers.class);

    private ChaosKafkaErrorHandlers() {
    }

    /**
     * 创建标准 Kafka 消费错误处理器。
     *
     * @param kafkaOperations Kafka 发送入口，为 {@code null} 时退回日志恢复器
     * @param maxRetries 最大重试次数（不含首次执行）
     * @param backoffInterval 重试间隔
     * @param deadLetterEnabled 是否在耗尽重试后转发死信 Topic
     * @param deadLetterSuffix 死信 Topic 后缀，默认 {@code .DLT}
     * @return Kafka 通用错误处理器
     */
    public static CommonErrorHandler create(
            KafkaOperations<?, ?> kafkaOperations,
            long maxRetries,
            Duration backoffInterval,
            boolean deadLetterEnabled,
            String deadLetterSuffix) {
        String suffix = deadLetterSuffix == null || deadLetterSuffix.isBlank() ? ".DLT" : deadLetterSuffix.trim();
        long intervalMs = backoffInterval == null || backoffInterval.isNegative() ? 0L : backoffInterval.toMillis();
        long retries = Math.max(maxRetries, 0L);
        ConsumerRecordRecoverer recoverer = createRecoverer(kafkaOperations, deadLetterEnabled, suffix);
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(recoverer, new FixedBackOff(intervalMs, retries));
        errorHandler.addNotRetryableExceptions(BizException.class, IllegalArgumentException.class);
        return errorHandler;
    }

    private static ConsumerRecordRecoverer createRecoverer(
            KafkaOperations<?, ?> kafkaOperations,
            boolean deadLetterEnabled,
            String suffix) {
        if (deadLetterEnabled && kafkaOperations != null) {
            return new DeadLetterPublishingRecoverer(
                    kafkaOperations,
                    (record, ex) -> new TopicPartition(record.topic() + suffix, record.partition()));
        }
        return (record, ex) -> log.error(
                "Kafka message exhausted retries without DLT forwarder, topic={}, partition={}, offset={}",
                record.topic(), record.partition(), record.offset(), ex);
    }
}
