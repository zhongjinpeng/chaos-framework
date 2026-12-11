package com.chaos.examples.mall.promotion.application.result;

import java.math.BigDecimal;

/**
 * 优惠试算结果。
 *
 * @param appliedCoupon 实际使用的优惠券编码，未使用时为空串
 * @param discountAmount 优惠金额
 * @param payableAmount 折后应付金额
 * @author Michael
 * @since 1.0.0
 */
public record DiscountQuoteResult(
        String appliedCoupon,
        BigDecimal discountAmount,
        BigDecimal payableAmount
) {
}
