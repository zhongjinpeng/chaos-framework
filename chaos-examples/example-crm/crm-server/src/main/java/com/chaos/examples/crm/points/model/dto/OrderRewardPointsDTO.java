package com.chaos.examples.crm.points.model.dto;

import java.math.BigDecimal;

/**
 * 下单奖励积分入参 DTO：由订单服务集成事件转换而来的 CRM 本地模型。
 *
 * <p>消息监听器先把 {@code OrderCreatedIntegrationEvent} 转换为本类型，再交给积分业务处理；
 * 订单服务的消息契约演进不会扩散到积分规则代码。</p>
 *
 * @param eventId 来源集成事件 ID（消费幂等键，便于追溯）
 * @param tenantId 租户标识
 * @param customerId 下单客户主键
 * @param orderNo 订单编号，作为积分流水的关联业务单号
 * @param orderAmount 订单金额，单位：元
 * @author Michael
 * @since 1.0.0
 */
public record OrderRewardPointsDTO(
        String eventId,
        String tenantId,
        Long customerId,
        String orderNo,
        BigDecimal orderAmount
) {
}
