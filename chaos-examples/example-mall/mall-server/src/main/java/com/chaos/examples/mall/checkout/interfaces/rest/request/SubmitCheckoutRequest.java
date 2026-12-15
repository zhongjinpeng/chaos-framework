package com.chaos.examples.mall.checkout.interfaces.rest.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

/**
 * 商城结算下单 HTTP 请求参数。
 *
 * @param orderNo 订单号
 * @param skuCode 商品 SKU 编码
 * @param quantity 购买数量
 * @param unitPrice 商品单价
 * @param couponCode 可选优惠券码
 * @author Michael
 * @since 1.0.0
 */
public record SubmitCheckoutRequest(
        @NotBlank String orderNo,
        @NotBlank String skuCode,
        @Positive int quantity,
        @NotNull @DecimalMin("0.01") BigDecimal unitPrice,
        String couponCode
) {
}
