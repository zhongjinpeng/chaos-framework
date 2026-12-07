package com.chaos.examples.mall.promotion.facade;

import com.chaos.examples.mall.promotion.facade.dto.DiscountQuoteDTO;
import java.math.BigDecimal;

/**
 * 营销优惠子模块对外公开门面接口。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface PromotionFacade {

    /**
     * 计算订单优惠金额与实付金额。
     *
     * @param tenantId 租户标识
     * @param couponCode 优惠券码
     * @param originalAmount 原始商品总金额
     * @return 优惠试算结果 DTO
     */
    DiscountQuoteDTO quoteDiscount(String tenantId, String couponCode, BigDecimal originalAmount);

    /**
     * 查询指定 SKU 累计热销热度计数。
     *
     * @param skuCode SKU 编码
     * @return 累计预占件数
     */
    int hotSaleCounter(String skuCode);
}
