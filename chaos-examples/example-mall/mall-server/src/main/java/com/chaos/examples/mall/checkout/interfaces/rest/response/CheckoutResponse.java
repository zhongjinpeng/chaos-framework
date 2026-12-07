package com.chaos.examples.mall.checkout.interfaces.rest.response;

import com.chaos.examples.mall.checkout.application.result.CheckoutResult;
import java.math.BigDecimal;

/**
 * 商城结算下单 HTTP 响应视图。
 *
 * @param remoteOrderId 远程订单主键
 * @param orderNo 订单号
 * @param reservationId 库存预占流水号
 * @param originalAmount 原始总价
 * @param discountAmount 优惠金额
 * @param payableAmount 实付金额
 * @param remoteOrderStatus 远程订单状态
 * @author Michael
 * @since 1.0.0
 */
public record CheckoutResponse(
        Long remoteOrderId,
        String orderNo,
        String reservationId,
        BigDecimal originalAmount,
        BigDecimal discountAmount,
        BigDecimal payableAmount,
        String remoteOrderStatus
) {

    /**
     * 应用层输出转换为 REST 响应视图。
     */
    public static CheckoutResponse from(CheckoutResult result) {
        return new CheckoutResponse(
                result.remoteOrderId(),
                result.orderNo(),
                result.reservationId(),
                result.originalAmount(),
                result.discountAmount(),
                result.payableAmount(),
                result.remoteOrderStatus());
    }
}
