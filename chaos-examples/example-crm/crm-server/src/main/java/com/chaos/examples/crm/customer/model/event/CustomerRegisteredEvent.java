package com.chaos.examples.crm.customer.model.event;

import com.chaos.domain.model.DomainEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * 客户注册成功公开事件。
 *
 * <p>位于 {@code crm.customer.model.event} 公开模型包下，供同一服务内的兄弟子模块（如 {@code crm-points}）
 * 通过 {@code @EventListener} / {@code @TransactionalEventListener} 解耦监听并自动发放新客欢迎积分。</p>
 *
 * @param eventId 事件唯一标识
 * @param occurredAt 发生时间
 * @param customerId 客户主键
 * @param tenantId 租户标识
 * @param customerCode 客户编码
 * @param level 客户等级
 * @author Michael
 * @since 1.0.0
 */
public record CustomerRegisteredEvent(
        String eventId,
        Instant occurredAt,
        Long customerId,
        String tenantId,
        String customerCode,
        String level
) implements DomainEvent {

    @Override
    public String aggregateId() {
        return String.valueOf(customerId);
    }

    /**
     * 构造客户注册成功事件。
     */
    public static CustomerRegisteredEvent of(Long customerId, String tenantId, String customerCode, String level) {
        return new CustomerRegisteredEvent(
                UUID.randomUUID().toString(),
                Instant.now(),
                customerId,
                tenantId,
                customerCode,
                level);
    }
}
