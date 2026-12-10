package com.chaos.examples.crm.ticket.client.impl;

import com.chaos.core.exception.BizException;
import com.chaos.examples.crm.ticket.client.dto.RemoteOrderDTO;
import com.chaos.examples.order.api.dto.OrderDTO;
import com.chaos.examples.order.api.error.OrderErrorCode;

/**
 * 订单服务契约 {@link OrderDTO} 到 CRM 自有模型 {@link RemoteOrderDTO} 的防腐转换。
 *
 * <p>Feign 与 RestClient 两种客户端实现共用，保证转换规则只有一份。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class RemoteOrderConverter {

    private RemoteOrderConverter() {
    }

    /**
     * 转换远程订单；远程返回空数据时按订单不存在处理。
     *
     * @param order 订单服务契约 DTO
     * @return CRM 自有远程订单模型
     */
    static RemoteOrderDTO toRemoteOrder(OrderDTO order) {
        if (order == null) {
            throw new BizException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        return new RemoteOrderDTO(order.orderNo(), order.amount(), order.canceled());
    }
}
