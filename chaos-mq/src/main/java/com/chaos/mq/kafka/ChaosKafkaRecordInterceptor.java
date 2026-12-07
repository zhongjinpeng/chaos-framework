package com.chaos.mq.kafka;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.consumer.IdempotentMessageConsumer;
import com.chaos.mq.consumer.MessageRetryLaterException;
import com.chaos.trace.TraceContext;
import com.chaos.trace.TraceContextSnapshot;
import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.listener.RecordInterceptor;

/**
 * Spring Kafka 消费容器级拦截器：自动还原上游链路/租户/用户/灰度上下文并织入两段式消费幂等。
 *
 * <p>挂载到 {@code ConcurrentKafkaListenerContainerFactory} 后，普通 {@code @KafkaListener} 方法无需手工调用
 * {@code ReliableMessageConsumerFactory.wrap} 即可获得上下文还原与幂等保护；若业务代码同时显式使用了
 * {@link IdempotentMessageConsumer}，两者通过线程级重入登记协同工作，不会发生重复加锁冲突。</p>
 *
 * @param <K> 消息 key 类型
 * @param <V> 消息体类型
 * @author Michael
 * @since 1.0.0
 */
public class ChaosKafkaRecordInterceptor<K, V> implements RecordInterceptor<K, V> {

    private static final Duration DEFAULT_TTL = Duration.ofDays(1);

    private static final Duration DEFAULT_PROCESSING_TTL = Duration.ofMinutes(5);

    private final ThreadLocal<InterceptState> currentState = new ThreadLocal<>();

    private final IdempotentRepository idempotentRepository;

    private final boolean idempotentRequired;

    private final String consumerGroup;

    private final String appName;

    private final Duration idempotentTtl;

    private final Duration processingTtl;

    /**
     * 创建 Kafka 消费拦截器。
     *
     * @param idempotentRepository 幂等存储，关闭幂等时可为 {@code null}
     * @param idempotentRequired 是否强制要求幂等存储
     * @param consumerGroup 消费组标识
     * @param appName 当前应用名称
     * @param idempotentTtl 完成标记保留时长
     * @param processingTtl 处理中标记保留时长
     */
    public ChaosKafkaRecordInterceptor(
            IdempotentRepository idempotentRepository,
            boolean idempotentRequired,
            String consumerGroup,
            String appName,
            Duration idempotentTtl,
            Duration processingTtl) {
        this.idempotentRepository = idempotentRepository;
        this.idempotentRequired = idempotentRequired;
        this.consumerGroup = consumerGroup == null ? "" : consumerGroup.trim();
        this.appName = appName == null ? "" : appName;
        this.idempotentTtl = positiveOrDefault(idempotentTtl, DEFAULT_TTL);
        this.processingTtl = positiveOrDefault(processingTtl, DEFAULT_PROCESSING_TTL);
    }

    @Override
    @SuppressWarnings("unchecked")
    public ConsumerRecord<K, V> intercept(ConsumerRecord<K, V> record, Consumer<K, V> consumer) {
        Objects.requireNonNull(record, "record must not be null");
        TraceContextSnapshot previous = TraceContext.capture();
        MessageEnvelope<V> envelope = KafkaMessageConsumerAdapter.toEnvelope((ConsumerRecord<String, V>) record);
        Map<String, String> headers = envelope.headers();
        TraceContext.startServer(
                headers.get(ChaosHeaders.TRACE_ID),
                headers.get(ChaosHeaders.TRACEPARENT),
                headers.get(ChaosHeaders.TRACESTATE),
                headers.get(ChaosHeaders.BAGGAGE),
                headers.get(ChaosHeaders.TENANT_ID),
                headers.get(ChaosHeaders.USER_ID),
                appName);
        String grayTag = headers.get(ChaosHeaders.GRAY_TAG);
        if (grayTag != null && !grayTag.isBlank()) {
            RequestContext.setGrayTag(grayTag);
            MdcSupport.putIfNotBlank(MdcKeys.GRAY_TAG, RequestContext.grayTag());
        }
        try {
            if (idempotentRequired && idempotentRepository == null) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "MQ 消费幂等已开启，但容器中没有 IdempotentRepository",
                        "chaos.mq.consumer.idempotent-enabled 默认为 true，幂等标记需要存储",
                        "引入 chaos-redis-starter 使用 Redis 幂等存储；确实不需要幂等时设置 chaos.mq.consumer.idempotent-enabled=false"));
            }
            if (idempotentRepository == null) {
                currentState.set(new InterceptState(previous, null, null, null, null));
                return record;
            }
            String baseKey = IdempotentMessageConsumer.buildBaseKey(
                    consumerGroup, envelope.topic(), envelope.messageId());
            String processingKey = baseKey + ":processing";
            String doneKey = baseKey + ":done";
            if (idempotentRepository.exists(doneKey)) {
                TraceContext.restore(previous);
                return null;
            }
            Optional<String> owner = idempotentRepository.acquire(processingKey, processingTtl);
            if (owner.isEmpty()) {
                throw new MessageRetryLaterException(
                        "message is being processed by another consumer: " + envelope.messageId());
            }
            if (idempotentRepository.exists(doneKey)) {
                idempotentRepository.release(processingKey, owner.get());
                TraceContext.restore(previous);
                return null;
            }
            IdempotentMessageConsumer.enterOuterGuard(baseKey);
            currentState.set(new InterceptState(previous, baseKey, processingKey, doneKey, owner.get()));
            return record;
        } catch (RuntimeException ex) {
            TraceContext.restore(previous);
            throw ex;
        }
    }

    @Override
    public void success(ConsumerRecord<K, V> record, Consumer<K, V> consumer) {
        InterceptState state = currentState.get();
        if (state != null && state.doneKey() != null && idempotentRepository != null) {
            idempotentRepository.save(state.doneKey(), idempotentTtl);
        }
    }

    @Override
    public void afterRecord(ConsumerRecord<K, V> record, Consumer<K, V> consumer) {
        InterceptState state = currentState.get();
        currentState.remove();
        if (state == null) {
            return;
        }
        try {
            if (state.baseKey() != null) {
                IdempotentMessageConsumer.exitOuterGuard(state.baseKey());
            }
            if (state.processingKey() != null && state.owner() != null && idempotentRepository != null) {
                idempotentRepository.release(state.processingKey(), state.owner());
            }
        } finally {
            TraceContext.restore(state.previous());
        }
    }

    private static Duration positiveOrDefault(Duration value, Duration defaultValue) {
        return value == null || value.isNegative() || value.isZero() ? defaultValue : value;
    }

    private record InterceptState(
            TraceContextSnapshot previous,
            String baseKey,
            String processingKey,
            String doneKey,
            String owner) {
    }
}
