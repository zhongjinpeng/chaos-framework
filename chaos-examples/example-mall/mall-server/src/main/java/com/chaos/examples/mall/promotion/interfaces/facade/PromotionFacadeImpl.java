package com.chaos.examples.mall.promotion.interfaces.facade;

import com.chaos.examples.mall.promotion.application.result.DiscountQuoteResult;
import com.chaos.examples.mall.promotion.application.service.PromotionApplicationService;
import com.chaos.examples.mall.promotion.facade.PromotionFacade;
import com.chaos.examples.mall.promotion.facade.dto.DiscountQuoteDTO;
import java.math.BigDecimal;
import org.springframework.stereotype.Component;

/**
 * 营销门面实现：兄弟业务包进程内调用的入站适配器，只做类型转换，业务规则在
 * {@link PromotionApplicationService}。
 *
 * @author Michael
 * @since 1.0.0
 */
@Component
public class PromotionFacadeImpl implements PromotionFacade {

    private final PromotionApplicationService promotionApplicationService;

    public PromotionFacadeImpl(PromotionApplicationService promotionApplicationService) {
        this.promotionApplicationService = promotionApplicationService;
    }

    @Override
    public DiscountQuoteDTO quoteDiscount(String tenantId, String couponCode, BigDecimal originalAmount) {
        DiscountQuoteResult result = promotionApplicationService.quoteDiscount(tenantId, couponCode, originalAmount);
        return new DiscountQuoteDTO(result.appliedCoupon(), result.discountAmount(), result.payableAmount());
    }

    @Override
    public int hotSaleCounter(String skuCode) {
        return promotionApplicationService.hotSaleCounter(skuCode);
    }
}
