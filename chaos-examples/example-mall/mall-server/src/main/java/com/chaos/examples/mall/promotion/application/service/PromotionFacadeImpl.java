package com.chaos.examples.mall.promotion.application.service;

import com.chaos.examples.mall.inventory.facade.event.StockReleasedEvent;
import com.chaos.examples.mall.inventory.facade.event.StockReservedEvent;
import com.chaos.examples.mall.promotion.facade.PromotionFacade;
import com.chaos.examples.mall.promotion.facade.dto.DiscountQuoteDTO;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * 营销子模块门面应用实现与进程内跨模块事件监听器。
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class PromotionFacadeImpl implements PromotionFacade {

    /**
     * VIP 九折优惠券编码，不区分大小写。
     */
    private static final String COUPON_VIP10 = "VIP10";

    /**
     * VIP 九折优惠券的折扣比例：优惠金额 = 原价 × 0.10。
     */
    private static final BigDecimal VIP10_RATE = new BigDecimal("0.10");

    /**
     * 折后最低应付金额，单位：元；避免优惠后出现 0 元订单。
     */
    private static final BigDecimal MIN_PAYABLE = new BigDecimal("0.01");

    private final Map<String, AtomicInteger> hotSaleCounters = new ConcurrentHashMap<>();

    @Override
    public DiscountQuoteDTO quoteDiscount(String tenantId, String couponCode, BigDecimal originalAmount) {
        if (couponCode == null || couponCode.isBlank()) {
            return new DiscountQuoteDTO("", BigDecimal.ZERO, originalAmount);
        }
        if (COUPON_VIP10.equalsIgnoreCase(couponCode.trim())) {
            BigDecimal discount = originalAmount.multiply(VIP10_RATE).setScale(2, RoundingMode.HALF_UP);
            BigDecimal payable = originalAmount.subtract(discount).max(MIN_PAYABLE);
            return new DiscountQuoteDTO(COUPON_VIP10, originalAmount.subtract(payable), payable);
        }
        return new DiscountQuoteDTO("", BigDecimal.ZERO, originalAmount);
    }

    /**
     * 订阅兄弟模块 {@code mall-inventory} 发布的公开事件 {@link StockReservedEvent}，解耦统计热销排行。
     *
     * @param event 库存预占事件
     */
    @EventListener
    public void onStockReserved(StockReservedEvent event) {
        hotSaleCounters.computeIfAbsent(event.skuCode(), k -> new AtomicInteger())
                .addAndGet(event.quantity());
    }

    /**
     * 订阅库存释放事件，回退对应的热销计数。
     *
     * <p>预占在 Saga 补偿中被释放时，预占事件已经计入热销统计，必须对称扣减，计数不会低于 0。</p>
     *
     * @param event 库存释放事件
     */
    @EventListener
    public void onStockReleased(StockReleasedEvent event) {
        AtomicInteger counter = hotSaleCounters.get(event.skuCode());
        if (counter != null) {
            counter.updateAndGet(current -> Math.max(0, current - event.quantity()));
        }
    }

    @Override
    public int hotSaleCounter(String skuCode) {
        AtomicInteger counter = hotSaleCounters.get(skuCode);
        return counter == null ? 0 : counter.get();
    }
}
