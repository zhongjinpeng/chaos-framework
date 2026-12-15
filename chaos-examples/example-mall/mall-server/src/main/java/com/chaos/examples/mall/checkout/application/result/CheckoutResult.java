package com.chaos.examples.mall.checkout.application.result;

import java.math.BigDecimal;

/**
 * 结算下单输出模型。
 *
 * @param remoteOrderId 远程订单服务返回的订单主键
 * @param orderNo 订单号
 * @param reservationId 本地库存子模块预占流水号
 * @param originalAmount 原始商品总金额
 * @param discountAmount 营销子模块优惠减免金额
 * @param payableAmount 最终实付金额
 * @param remoteOrderStatus 远程订单初始状态
 * @author Michael
 * @since 1.0.0
 */
public record CheckoutResult(
        Long remoteOrderId,
        String orderNo,
        String reservationId,
        BigDecimal originalAmount,
        BigDecimal discountAmount,
        BigDecimal payableAmount,
        String remoteOrderStatus
) {
}
