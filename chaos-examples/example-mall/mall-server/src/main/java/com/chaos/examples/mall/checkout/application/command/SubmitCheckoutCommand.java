package com.chaos.examples.mall.checkout.application.command;

import java.math.BigDecimal;

/**
 * 提交结算下单命令。
 *
 * @param orderNo 订单号
 * @param skuCode 商品 SKU 编码
 * @param quantity 购买数量
 * @param unitPrice 商品单价
 * @param couponCode 可选优惠券编码
 * @author Michael
 * @since 1.0.0
 */
public record SubmitCheckoutCommand(
        String orderNo,
        String skuCode,
        int quantity,
        BigDecimal unitPrice,
        String couponCode
) {
}
