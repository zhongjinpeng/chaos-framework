package com.chaos.examples.crm.ticket.client.dto;

import java.math.BigDecimal;

/**
 * CRM 自有的远程订单视图（防腐层模型）。
 *
 * <p>{@link com.chaos.examples.crm.ticket.client.OrderRemoteClient} 只返回本类型：订单服务契约 {@code order-api}
 * 的 DTO 只在 {@code ticket.client.impl} 内转换，售后业务只依赖自己需要的字段与语义（如“是否已取消”），
 * 订单契约演进（新增字段、新增状态）不会扩散到 CRM 的服务层。</p>
 *
 * @param orderNo 订单编号
 * @param amount 订单金额，单位：元
 * @param canceled 订单是否已取消
 * @author Michael
 * @since 1.0.0
 */
public record RemoteOrderDTO(
        String orderNo,
        BigDecimal amount,
        boolean canceled
) {
}
