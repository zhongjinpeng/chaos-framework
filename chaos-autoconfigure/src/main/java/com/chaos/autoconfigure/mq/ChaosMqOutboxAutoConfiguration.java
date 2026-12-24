package com.chaos.autoconfigure.mq;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.lock.DistributedLock;
import com.chaos.mq.MessagePublisher;
import com.chaos.mq.context.ContextHeaderSigner;
import com.chaos.mq.reliable.DeadLetterMessageHandler;
import com.chaos.mq.reliable.FixedRetryBackoffStrategy;
import com.chaos.mq.reliable.LoggingDeadLetterMessageHandler;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.autoconfigure.support.PeriodicTaskLifecycle;
import com.chaos.mq.reliable.ExponentialRetryBackoffStrategy;
import com.chaos.mq.reliable.OutboxDispatchScheduler;
import com.chaos.mq.reliable.OutboxHealth;
import com.chaos.mq.reliable.actuate.OutboxHealthIndicator;
import com.chaos.mq.reliable.actuate.OutboxOpsEndpoint;
import com.chaos.mq.reliable.OutboxMessageRepository;
import com.chaos.mq.reliable.OutboxMessageRoute;
import com.chaos.mq.reliable.OutboxPublisher;
import com.chaos.mq.reliable.ReliableMessageDispatcher;
import com.chaos.mq.reliable.RoutingMessagePublisher;
import com.chaos.mq.reliable.ReliableMessagePublisher;
import com.chaos.mq.reliable.ReliableMessageStatus;
import com.chaos.mq.reliable.RetryBackoffStrategy;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

/**
 * outbox 写入端与派发器自动装配。
 *
 * <p>装配链路：{@link OutboxPublisher}（业务事务内写 outbox）→ {@link ReliableMessageDispatcher}
 * → {@link OutboxDispatchLifecycle} 定时派发与清理。派发器需要同时存在 outbox 仓储，以及真实 {@link MessagePublisher} 或本地路由 {@link OutboxMessageRoute}；
 * 只有 outbox 仓储时仍可写入，消息会等到接入 MQ 后再发送。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(
        after = ChaosMqAutoConfiguration.class,
        beforeName = "com.chaos.autoconfigure.service.ChaosServiceAutoConfiguration")
@ConditionalOnProperty(prefix = "chaos.mq.outbox", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnClass(name = "com.chaos.mq.reliable.ReliableMessageDispatcher")
public class ChaosMqOutboxAutoConfiguration {

    private static final double RETRY_JITTER_FACTOR = 0.15;

    /**
     * 注册 outbox 写入端，业务事务内注入 {@link OutboxPublisher} 发布消息。
     */
    @Bean
    @ConditionalOnBean(OutboxMessageRepository.class)
    @ConditionalOnMissingBean
    public OutboxPublisher outboxPublisher(OutboxMessageRepository repository,
            ObjectProvider<ContextHeaderSigner> contextHeaderSigner) {
        return new ReliableMessagePublisher(repository).setContextHeaderSigner(contextHeaderSigner.getIfAvailable());
    }

    /**
     * 当同时引入 {@code chaos-service} 时，将 {@link OutboxPublisher} 自动适配为领域集成事件输出端口。
     *
     * <p>条件必须基于 {@link OutboxMessageRepository} 而不是 {@link OutboxPublisher}：Spring 先处理嵌套配置类、
     * 后注册外层 {@code @Bean}，在此判断 {@code @ConditionalOnBean(OutboxPublisher.class)} 时外层的
     * {@link #outboxPublisher} 尚未注册，条件恒为 false，集成事件会因没有输出端口而无法投递。
     * 仓储由前序的 {@code ChaosMqAutoConfiguration} 注册，与 {@link #outboxPublisher} 的生效条件一致。</p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "com.chaos.service.event.IntegrationEventOutboxPort")
    static class IntegrationEventOutboxConfiguration {

        @Bean
        @ConditionalOnBean(OutboxMessageRepository.class)
        @ConditionalOnMissingBean(com.chaos.service.event.IntegrationEventOutboxPort.class)
        com.chaos.service.event.IntegrationEventOutboxPort chaosIntegrationEventOutboxPort(
                OutboxPublisher outboxPublisher) {
            return (destination, event) -> {
                java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
                headers.put("X-Event-Type", event.eventType());
                headers.put("X-Event-Schema-Version", Integer.toString(event.schemaVersion()));
                if (event.aggregateId() != null && !event.aggregateId().isBlank()) {
                    headers.put("X-Aggregate-Id", event.aggregateId());
                }
                if (event.tenantId() != null && !event.tenantId().isBlank()) {
                    headers.put(com.chaos.core.constant.ChaosHeaders.TENANT_ID, event.tenantId());
                }
                if (event.traceId() != null && !event.traceId().isBlank()) {
                    headers.put(com.chaos.core.constant.ChaosHeaders.TRACE_ID, event.traceId());
                }
                com.chaos.mq.MessageEnvelope<?> envelope = new com.chaos.mq.MessageEnvelope<>(
                        event.eventId(),
                        destination,
                        event.eventType(),
                        event,
                        headers,
                        event.occurredAt()).withTraceHeaders();
                outboxPublisher.publish(envelope);
            };
        }
    }

    /**
     * 默认死信处理器：输出 ERROR 日志，便于告警发现。
     */
    @Bean
    @ConditionalOnMissingBean
    public DeadLetterMessageHandler deadLetterMessageHandler() {
        return new LoggingDeadLetterMessageHandler();
    }

    /**
     * 按 {@code chaos.mq.outbox.dispatcher.retry-strategy} 注册固定间隔（默认）或指数退避重试策略。
     */
    @Bean
    @ConditionalOnMissingBean
    public RetryBackoffStrategy retryBackoffStrategy(ChaosMqProperties properties) {
        ChaosMqProperties.Dispatcher dispatcher = properties.getOutbox().getDispatcher();
        if (dispatcher.getRetryStrategy() != ChaosMqProperties.RetryStrategy.EXPONENTIAL) {
            return new FixedRetryBackoffStrategy(dispatcher.getRetryBackoff());
        }
        if (dispatcher.getRetryMaxBackoff().compareTo(dispatcher.getRetryBackoff()) < 0) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "Outbox 指数退避配置无效",
                    "chaos.mq.outbox.dispatcher.retry-max-backoff 小于 retry-backoff",
                    "调大 retry-max-backoff，或调小 retry-backoff"));
        }
        return new ExponentialRetryBackoffStrategy(dispatcher.getRetryBackoff(), dispatcher.getRetryMaxBackoff(),
                dispatcher.getRetryMultiplier(), RETRY_JITTER_FACTOR);
    }

    /**
     * 存在 outbox 仓储，且有真实发布器或本地投递路由时注册派发器。
     */
    @Bean
    @ConditionalOnBean(OutboxMessageRepository.class)
    @Conditional(OutboxTargetCondition.class)
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.mq.outbox.dispatcher", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    public ReliableMessageDispatcher reliableMessageDispatcher(
            OutboxMessageRepository repository,
            ObjectProvider<MessagePublisher> messagePublisher,
            ObjectProvider<OutboxMessageRoute> routes,
            DeadLetterMessageHandler deadLetterMessageHandler,
            RetryBackoffStrategy retryBackoffStrategy,
            ChaosMqProperties properties,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        ChaosMqProperties.Outbox outbox = properties.getOutbox();
        List<OutboxMessageRoute> localRoutes = routes.orderedStream().toList();
        MessagePublisher transport = messagePublisher.getIfAvailable();
        return new ReliableMessageDispatcher(
                repository,
                localRoutes.isEmpty() ? transport : new RoutingMessagePublisher(localRoutes, transport),
                deadLetterMessageHandler,
                retryBackoffStrategy,
                Clock.systemUTC(),
                outbox.getDispatcher().getMaxRetryTimes(),
                outbox.getClaimTimeout(),
                metricsProvider.getIfAvailable(),
                outbox.getDispatcher().getConcurrency());
    }

    /**
     * 有可投递的目标：真实发布器或本地路由。都没有时不派发，消息留在表中等待接入。
     */
    static class OutboxTargetCondition extends AnyNestedCondition {

        OutboxTargetCondition() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnBean(MessagePublisher.class)
        static class HasMessagePublisher {
        }

        @ConditionalOnBean(OutboxMessageRoute.class)
        static class HasLocalRoute {
        }
    }

    /**
     * 注册 outbox 积压判定。
     */
    @Bean
    @ConditionalOnBean(OutboxMessageRepository.class)
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.mq.outbox.health", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    public OutboxHealth outboxHealth(OutboxMessageRepository repository, ChaosMqProperties properties) {
        ChaosMqProperties.Health health = properties.getOutbox().getHealth();
        return new OutboxHealth(repository, health.getPendingThreshold(), health.getDeadLetterThreshold());
    }

    /**
     * 存在 Actuator 时把积压判定暴露为健康项。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    static class OutboxHealthIndicatorConfiguration {

        @Bean
        @ConditionalOnBean(OutboxHealth.class)
        @ConditionalOnMissingBean
        OutboxHealthIndicator chaosMqOutboxHealthIndicator(OutboxHealth outboxHealth) {
            return new OutboxHealthIndicator(outboxHealth);
        }
    }

    /**
     * 存在 Actuator 时可选暴露 Outbox 死信查询/重放/归档运维端点（默认关闭）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({Endpoint.class, OutboxOpsEndpoint.class})
    @ConditionalOnProperty(prefix = "chaos.mq.outbox.ops-endpoint", name = "enabled", havingValue = "true")
    static class OutboxOpsEndpointConfiguration {

        @Bean
        @ConditionalOnBean(OutboxMessageRepository.class)
        @ConditionalOnMissingBean
        OutboxOpsEndpoint chaosMqOutboxOpsEndpoint(
                OutboxMessageRepository repository,
                ObjectProvider<Clock> clockProvider,
                ChaosMqProperties properties,
                ObjectProvider<com.chaos.core.ops.OpsAuditRecorder> opsAuditRecorder) {
            return new OutboxOpsEndpoint(repository, clockProvider.getIfAvailable(Clock::systemUTC),
                    properties.getOutbox().getOpsEndpoint().getMinRetention())
                    .setOpsAuditRecorder(opsAuditRecorder.getIfAvailable());
        }
    }

    /**
     * 存在 Micrometer 时把积压深度和死信存量注册为 gauge。
     *
     * <p>健康检查只回答"是否超阈值"，趋势和容量规划需要连续曲线，因此两者都要有。</p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
    static class OutboxMetricsConfiguration {

        static final Duration GAUGE_CACHE_TTL = Duration.ofSeconds(5);

        @Bean
        @ConditionalOnBean({OutboxMessageRepository.class, MeterRegistry.class})
        @ConditionalOnMissingBean(name = "chaosMqOutboxPendingGauge")
        Gauge chaosMqOutboxPendingGauge(OutboxMessageRepository repository, MeterRegistry meterRegistry) {
            // countByStatus 不支持时返回 -1，Prometheus 上表现为负值，一眼能看出"没接上"而不是"积压为 0"。
            OutboxGaugeCache cache = new OutboxGaugeCache(repository::countUnsent, GAUGE_CACHE_TTL, System::nanoTime);
            return Gauge.builder(ChaosMeterNames.MQ_OUTBOX_PENDING,
                            cache, OutboxGaugeCache::getAsLong)
                    .description("Outbox messages not yet completed (pending, retrying, sending)")
                    .register(meterRegistry);
        }

        @Bean
        @ConditionalOnBean({OutboxMessageRepository.class, MeterRegistry.class})
        @ConditionalOnMissingBean(name = "chaosMqOutboxDeadLetterGauge")
        Gauge chaosMqOutboxDeadLetterGauge(OutboxMessageRepository repository, MeterRegistry meterRegistry) {
            OutboxGaugeCache cache = new OutboxGaugeCache(
                    () -> repository.countByStatus(ReliableMessageStatus.DEAD_LETTER),
                    GAUGE_CACHE_TTL,
                    System::nanoTime);
            return Gauge.builder(ChaosMeterNames.MQ_OUTBOX_DEAD_LETTER,
                            cache, OutboxGaugeCache::getAsLong)
                    .description("Outbox messages in dead-letter status")
                    .register(meterRegistry);
        }
    }

    /**
     * Outbox 存量 Gauge 的轻量短期 TTL 缓存（默认 5 秒），防止多监控系统高频并发抓取同步穿透 {@code SELECT COUNT(*)}。
     */
    static final class OutboxGaugeCache implements LongSupplier {

        private final LongSupplier loader;

        private final long ttlNanos;

        private final LongSupplier nanoClock;

        private final AtomicReference<Sample> cached = new AtomicReference<>();

        OutboxGaugeCache(LongSupplier loader, Duration ttl, LongSupplier nanoClock) {
            this.loader = Objects.requireNonNull(loader, "loader must not be null");
            this.ttlNanos = Math.max(0L, Objects.requireNonNull(ttl, "ttl must not be null").toNanos());
            this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock must not be null");
        }

        @Override
        public long getAsLong() {
            if (ttlNanos == 0L) {
                return loader.getAsLong();
            }
            long now = nanoClock.getAsLong();
            Sample current = cached.get();
            if (current != null && now - current.sampledAtNanos() < ttlNanos) {
                return current.value();
            }
            synchronized (this) {
                now = nanoClock.getAsLong();
                current = cached.get();
                if (current != null && now - current.sampledAtNanos() < ttlNanos) {
                    return current.value();
                }
                long fresh = loader.getAsLong();
                cached.set(new Sample(fresh, nanoClock.getAsLong()));
                return fresh;
            }
        }

        private record Sample(long value, long sampledAtNanos) {
        }
    }

    /**
     * 注册派发调度器，随 Spring 容器启动和关闭。
     */
    @Bean
    @ConditionalOnBean(OutboxMessageRepository.class)
    @Conditional(OutboxTargetCondition.class)
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.mq.outbox.dispatcher", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    public OutboxDispatchLifecycle outboxDispatchLifecycle(
            ReliableMessageDispatcher dispatcher,
            ChaosMqProperties properties,
            ObjectProvider<DistributedLock> distributedLockProvider) {
        ChaosMqProperties.Dispatcher dispatcherProperties = properties.getOutbox().getDispatcher();
        ChaosMqProperties.Cleanup cleanup = properties.getOutbox().getCleanup();
        return new OutboxDispatchLifecycle(new OutboxDispatchScheduler(
                dispatcher,
                new OutboxDispatchScheduler.Settings(
                        dispatcherProperties.getInitialDelay(),
                        dispatcherProperties.getInterval(),
                        dispatcherProperties.getBatchSize(),
                        10,
                        cleanup.isEnabled(),
                        cleanup.getInterval(),
                        cleanup.getRetention(),
                        cleanup.getBatchSize()),
                distributedLockProvider.getIfAvailable()));
    }

    /**
     * 把 outbox 调度器接入 Spring 生命周期：派发由调度器自身线程执行，已发送消息清理是框架周期任务，
     * 经 {@link PeriodicTaskLifecycle} 随同启动和停止。
     */
    public static class OutboxDispatchLifecycle implements SmartLifecycle {

        private final OutboxDispatchScheduler scheduler;

        private final PeriodicTaskLifecycle cleanupLifecycle;

        /**
         * 创建生命周期适配器。
         */
        public OutboxDispatchLifecycle(OutboxDispatchScheduler scheduler) {
            this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
            this.cleanupLifecycle = scheduler.cleanupTask().map(PeriodicTaskLifecycle::new).orElse(null);
        }

        @Override
        public void start() {
            scheduler.start();
            if (cleanupLifecycle != null) {
                cleanupLifecycle.start();
            }
        }

        @Override
        public void stop() {
            scheduler.stop();
            if (cleanupLifecycle != null) {
                cleanupLifecycle.stop();
            }
        }

        @Override
        public boolean isRunning() {
            return scheduler.isRunning();
        }

        /**
         * 返回底层调度器。
         */
        public OutboxDispatchScheduler scheduler() {
            return scheduler;
        }
    }
}
