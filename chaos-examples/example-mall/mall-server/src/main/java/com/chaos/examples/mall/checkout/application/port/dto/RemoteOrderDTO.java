package com.chaos.examples.mall.checkout.application.port.dto;

import java.math.BigDecimal;

/**
 * 远程订单创建防腐层传输对象（DTO）。
 *
 * @param orderId 远程订单主键
 * @param orderNo 订单号
 * @param payableAmount 订单金额
 * @param status 订单状态编码
 * @author Michael
 * @since 1.0.0
 */
public record RemoteOrderDTO(
        Long orderId,
        String orderNo,
        BigDecimal payableAmount,
        String status
) {
}
