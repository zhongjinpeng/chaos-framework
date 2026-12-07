package com.chaos.service.event;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.domain.event.IntegrationEvent;
import com.chaos.domain.model.AggregateRoot;
import com.chaos.domain.model.DomainEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 聚合领域事件与跨服务 Outbox 集成事件的统一协调中继器。
 *
 * <p>在同一个本地业务事务内完成两项动作：</p>
 * <ol>
 *     <li>将聚合产生的全部 {@link DomainEvent} 提交给 {@link DomainEventPublisher}（在 {@code afterCommit} 触发进程内订阅者）；</li>
 *     <li>对注册了 {@link IntegrationEventConverter} 的领域事件（支持一对多扇出），同步在<strong>当前事务内</strong>转换为
 *     {@link IntegrationEvent} 并写入 {@link IntegrationEventOutboxPort}，保证业务表与 Outbox 表同生共死。</li>
 * </ol>
 *
 * @author Michael
 * @since 1.0.0
 */
public class OutboxIntegrationEventRelay {

    private static final ThreadLocal<Set<DomainEvent>> RELAYING_EVENTS = new ThreadLocal<>();

    private final DomainEventPublisher domainEventPublisher;

    private final IntegrationEventOutboxPort outboxPort;

    private final Map<Class<?>, List<IntegrationEventConverter<?, ?>>> converters;

    /**
     * 构造领域事件与 Outbox 集成事件中继器。
     *
     * @param domainEventPublisher 进程内领域事件发布器
     * @param outboxPort Outbox 持久化端口；为 {@code null} 时仅发布进程内领域事件
     * @param converterList 领域事件到集成事件的转换器集合（同一领域事件可注册多个转换器扇出）
     * @throws ChaosDiagnosticException 注册了转换器但 {@code outboxPort} 为 {@code null} 时抛出：
     *         此时集成事件无处投递，会被静默丢弃，跨服务数据将永久不一致
     */
    public OutboxIntegrationEventRelay(
            DomainEventPublisher domainEventPublisher,
            IntegrationEventOutboxPort outboxPort,
            List<IntegrationEventConverter<?, ?>> converterList) {
        this.domainEventPublisher = Objects.requireNonNull(
                domainEventPublisher, "domainEventPublisher must not be null");
        this.outboxPort = outboxPort;
        Map<Class<?>, List<IntegrationEventConverter<?, ?>>> grouped = new LinkedHashMap<>();
        int converterCount = 0;
        if (converterList != null) {
            for (IntegrationEventConverter<?, ?> converter : converterList) {
                Class<?> eventType = Objects.requireNonNull(
                        converter.domainEventType(), "domainEventType must not be null");
                grouped.computeIfAbsent(eventType, ignored -> new ArrayList<>()).add(converter);
                converterCount++;
            }
        }
        Map<Class<?>, List<IntegrationEventConverter<?, ?>>> immutable = new LinkedHashMap<>();
        grouped.forEach((key, list) -> immutable.put(key, List.copyOf(list)));
        this.converters = Map.copyOf(immutable);
        if (outboxPort == null && converterCount > 0) {
            throw new ChaosDiagnosticException(new ChaosDiagnostic(
                    "已注册 " + converterCount + " 个 IntegrationEventConverter，但容器中没有 IntegrationEventOutboxPort，"
                            + "跨服务集成事件将被静默丢弃",
                    List.of("未引入 chaos-mq-starter，或未配置 Outbox 存储，导致没有 OutboxPublisher Bean"),
                    List.of("引入 chaos-mq-starter 并启用 JDBC Outbox（chaos.mq.outbox.*）",
                            "或自行声明 IntegrationEventOutboxPort Bean",
                            "若服务不对外发布集成事件，删除 IntegrationEventConverter Bean")));
        }
    }

    /**
     * 拉取聚合根上待发布的全部领域事件，完成进程内发布登记与事务性 Outbox 写入。
     *
     * @param aggregate 刚完成状态变更持久化的聚合根
     */
    public void relay(AggregateRoot<?> aggregate) {
        Objects.requireNonNull(aggregate, "aggregate must not be null");
        relayAll(aggregate.pullDomainEvents());
    }

    /**
     * 处理指定领域事件列表。
     *
     * @param events 领域事件列表
     */
    public void relayAll(List<DomainEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        Set<DomainEvent> active = getOrCreateRelayingSet();
        active.addAll(events);
        try {
            for (DomainEvent event : events) {
                enqueueConverted(event);
            }
            domainEventPublisher.publishAll(events);
        } finally {
            active.removeAll(events);
            if (active.isEmpty()) {
                RELAYING_EVENTS.remove();
            }
        }
    }

    /**
     * 判断指定领域事件当前是否正由 {@link #relayAll(List)} 处理，用于避免直接调用 {@code DomainEventPublisher} 时重复入队。
     *
     * @param event 领域事件
     * @return 正在中继处理中返回 {@code true}
     */
    public boolean isRelaying(DomainEvent event) {
        Set<DomainEvent> active = RELAYING_EVENTS.get();
        return active != null && active.contains(event);
    }

    /**
     * 将匹配的单个领域事件转换为集成事件并写入 Outbox。
     *
     * @param event 领域事件
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void enqueueConverted(DomainEvent event) {
        if (event == null || outboxPort == null || converters.isEmpty()) {
            return;
        }
        List<IntegrationEventConverter<?, ?>> matched = converters.get(event.getClass());
        if (matched == null || matched.isEmpty()) {
            return;
        }
        for (IntegrationEventConverter converter : matched) {
            IntegrationEvent integrationEvent = converter.convert(event);
            if (integrationEvent != null) {
                outboxPort.enqueue(converter.destination(), integrationEvent);
            }
        }
    }

    private static Set<DomainEvent> getOrCreateRelayingSet() {
        Set<DomainEvent> active = RELAYING_EVENTS.get();
        if (active == null) {
            active = Collections.newSetFromMap(new IdentityHashMap<>());
            RELAYING_EVENTS.set(active);
        }
        return active;
    }
}
