package com.chaos.mq.kafka;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.RequestContext;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.consumer.ContextHeaderTrustPolicy;
import com.chaos.mq.consumer.IdempotentMessageConsumer;
import com.chaos.mq.consumer.MessageRetryLaterException;
import com.chaos.trace.TraceContext;
import com.chaos.trace.TraceContextSnapshot;
import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.kafka.support.KafkaUtils;

/**
 * Spring Kafka 消费容器级拦截器：自动还原上游链路/租户/用户/灰度上下文并织入两段式消费幂等。
 *
 * <p>挂载到 {@code ConcurrentKafkaListenerContainerFactory} 后，普通 {@code @KafkaListener} 方法无需手工调用
 * {@code ReliableMessageConsumerFactory.wrap} 即可获得上下文还原与幂等保护；若业务代码同时显式使用了
 * {@link IdempotentMessageConsumer}，两者通过线程级重入登记协同工作，不会发生重复加锁冲突。</p>
 *
 * <p>信任边界：消息头中的租户 / 用户会写入请求上下文并驱动 MyBatis 租户改写，只对
 * {@link ContextHeaderTrustPolicy} 允许的 topic 还原（默认信任全部 topic，兼容旧行为）。</p>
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

    private final ContextHeaderTrustPolicy trustPolicy;

    /**
     * 创建信任全部 topic 上下文消息头的 Kafka 消费拦截器。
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
        this(idempotentRepository, idempotentRequired, consumerGroup, appName, idempotentTtl, processingTtl,
                ContextHeaderTrustPolicy.trustAll());
    }

    /**
     * 创建 Kafka 消费拦截器。
     *
     * @param idempotentRepository 幂等存储，关闭幂等时可为 {@code null}
     * @param idempotentRequired 是否强制要求幂等存储
     * @param consumerGroup 消费组标识
     * @param appName 当前应用名称
     * @param idempotentTtl 完成标记保留时长
     * @param processingTtl 处理中标记保留时长
     * @param trustPolicy 租户 / 用户消息头信任策略，为 {@code null} 时信任全部 topic
     */
    public ChaosKafkaRecordInterceptor(
            IdempotentRepository idempotentRepository,
            boolean idempotentRequired,
            String consumerGroup,
            String appName,
            Duration idempotentTtl,
            Duration processingTtl,
            ContextHeaderTrustPolicy trustPolicy) {
        this.trustPolicy = trustPolicy == null ? ContextHeaderTrustPolicy.trustAll() : trustPolicy;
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
        if (isReplayForAnotherGroup(record)) {
            return null;
        }
        TraceContextSnapshot previous = TraceContext.capture();
        MessageEnvelope<V> envelope = KafkaMessageConsumerAdapter.toEnvelope((ConsumerRecord<String, V>) record);
        Map<String, String> headers = envelope.headers();
        // 租户 / 用户会驱动 MyBatis 租户改写，只信任策略允许的 topic；trace 与灰度标签始终还原。
        boolean trusted = trustPolicy.trusts(envelope.topic());
        TraceContext.startServer(
                headers.get(ChaosHeaders.TRACE_ID),
                headers.get(ChaosHeaders.TRACEPARENT),
                headers.get(ChaosHeaders.TRACESTATE),
                headers.get(ChaosHeaders.BAGGAGE),
                trusted ? headers.get(ChaosHeaders.TENANT_ID) : null,
                trusted ? headers.get(ChaosHeaders.USER_ID) : null,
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
            // 同一应用内不同 groupId 的监听器必须各自消费，幂等键使用监听容器的实际消费组
            String containerGroup = KafkaUtils.getConsumerGroupId();
            String baseKey = IdempotentMessageConsumer.buildBaseKey(
                    containerGroup == null || containerGroup.isBlank() ? consumerGroup : containerGroup,
                    envelope.topic(), envelope.messageId());
            // 业务手工包装使用配置的消费组生成键，登记后内层不再重复占位
            String innerKey = IdempotentMessageConsumer.buildBaseKey(
                    consumerGroup, envelope.topic(), envelope.messageId());
            String processingKey = baseKey + ":processing";
            String doneKey = baseKey + ":done";
            if (idempotentRepository.exists(doneKey)) {
                restorePreviousContext(previous);
                return null;
            }
            Optional<String> owner = idempotentRepository.acquire(processingKey, processingTtl);
            if (owner.isEmpty()) {
                throw new MessageRetryLaterException(
                        "message is being processed by another consumer: " + envelope.messageId());
            }
            if (idempotentRepository.exists(doneKey)) {
                idempotentRepository.release(processingKey, owner.get());
                restorePreviousContext(previous);
                return null;
            }
            IdempotentMessageConsumer.enterOuterGuard(innerKey);
            currentState.set(new InterceptState(previous, innerKey, processingKey, doneKey, owner.get()));
            return record;
        } catch (RuntimeException ex) {
            restorePreviousContext(previous);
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
            ContextPropagation.clearAll();
            return;
        }
        try {
            if (state.innerKey() != null) {
                IdempotentMessageConsumer.exitOuterGuard(state.innerKey());
            }
            if (state.processingKey() != null && state.owner() != null && idempotentRepository != null) {
                idempotentRepository.release(state.processingKey(), state.owner());
            }
        } finally {
            restorePreviousContext(state.previous());
        }
    }

    /**
     * 死信重放只面向当初失败的消费组，其他组已经处理过该消息。
     */
    private static boolean isReplayForAnotherGroup(ConsumerRecord<?, ?> record) {
        Header target = record.headers().lastHeader(MessageHeaders.REPLAY_TARGET_GROUP);
        String group = KafkaUtils.getConsumerGroupId();
        return target != null && target.value() != null && group != null && !group.isBlank()
                && !group.equals(new String(target.value(), StandardCharsets.UTF_8));
    }

    private static void restorePreviousContext(TraceContextSnapshot previous) {
        ContextPropagation.clearAll();
        if (previous != null) {
            TraceContext.restore(previous);
        }
    }

    private static Duration positiveOrDefault(Duration value, Duration defaultValue) {
        return value == null || value.isNegative() || value.isZero() ? defaultValue : value;
    }

    private record InterceptState(
            TraceContextSnapshot previous,
            String innerKey,
            String processingKey,
            String doneKey,
            String owner) {
    }
}
