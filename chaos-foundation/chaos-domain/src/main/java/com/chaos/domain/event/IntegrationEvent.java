package com.chaos.domain.event;

import java.time.Instant;

/**
 * 跨限界上下文（Bounded Context）/ 跨微服务集成事件契约。
 *
 * <p>与进程内聚合状态变更产生的 {@link com.chaos.domain.model.DomainEvent} 严格区分：</p>
 * <ul>
 *     <li>{@code DomainEvent} 面向限界上下文内部模型协作，允许携带领域值对象且演进频繁；</li>
 *     <li>{@code IntegrationEvent} 作为对外发布的稳定契约（Published Language），显式携带 {@link #eventType()}、
 *     {@link #schemaVersion()}、{@link #tenantId()} 与 {@link #traceId()}，通常经由事务性 Outbox 投递至消息中间件。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface IntegrationEvent {

    /**
     * 全局唯一事件标识（供消费端幂等去重使用）。
     *
     * @return 事件唯一 ID
     */
    String eventId();

    /**
     * 稳定事件类型编码（例如 {@code order.created}）。
     *
     * @return 事件类型标识
     */
    String eventType();

    /**
     * 事件契约结构版本号（用于跨服务平滑演进与多版本兼容消费），默认 {@code 1}。
     *
     * @return 契约版本号
     */
    default int schemaVersion() {
        return 1;
    }

    /**
     * 关联的业务聚合根标识。
     *
     * @return 聚合根 ID
     */
    String aggregateId();

    /**
     * 事件所属租户标识（无多租户场景可为空串）。
     *
     * @return 租户 ID
     */
    default String tenantId() {
        return "";
    }

    /**
     * 产生该事件时的全链路追踪标识。
     *
     * @return Trace ID
     */
    default String traceId() {
        return "";
    }

    /**
     * 事件发生时间戳。
     *
     * @return UTC 时间点
     */
    Instant occurredAt();
}
