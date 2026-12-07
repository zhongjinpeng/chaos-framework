package com.chaos.examples.mall.promotion.facade.dto;

import java.math.BigDecimal;

/**
 * 营销优惠试算结果传输对象（DTO）。
 *
 * @param appliedCoupon 已应用的优惠码
 * @param discountAmount 优惠减免金额
 * @param payableAmount 折后实付金额
 * @author Michael
 * @since 1.0.0
 */
public record DiscountQuoteDTO(
        String appliedCoupon,
        BigDecimal discountAmount,
        BigDecimal payableAmount
) {
}
