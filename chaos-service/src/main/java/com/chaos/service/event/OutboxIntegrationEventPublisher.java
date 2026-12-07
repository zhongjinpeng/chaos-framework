package com.chaos.service.event;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.domain.event.IntegrationEvent;
import java.util.List;
import java.util.Objects;

/**
 * 基于 {@link IntegrationEventOutboxPort} 的跨服务集成事件发布器实现。
 *
 * @author Michael
 * @since 1.0.0
 */
public class OutboxIntegrationEventPublisher implements IntegrationEventPublisher {

    private final IntegrationEventOutboxPort outboxPort;

    /**
     * 创建集成事件发布器。
     *
     * @param outboxPort Outbox 输出端口；未启用 Outbox 时可为 {@code null}（实际调用 {@link #publish} 时抛出诊断异常）
     */
    public OutboxIntegrationEventPublisher(IntegrationEventOutboxPort outboxPort) {
        this.outboxPort = outboxPort;
    }

    @Override
    public void publish(String destination, IntegrationEvent event) {
        if (destination == null || destination.isBlank()) {
            throw new IllegalArgumentException("destination must not be blank");
        }
        Objects.requireNonNull(event, "event must not be null");
        if (outboxPort == null) {
            throw new ChaosDiagnosticException(new ChaosDiagnostic(
                    "无法发布集成事件 " + event.eventType() + "：容器中没有 IntegrationEventOutboxPort",
                    List.of("未引入 chaos-mq-starter，或未启用 JDBC Outbox（chaos.mq.outbox.*）"),
                    List.of("引入 chaos-mq-starter 并配置数据源与 Outbox 表",
                            "或自行注册 IntegrationEventOutboxPort Bean")));
        }
        outboxPort.enqueue(destination.trim(), event);
    }
}
