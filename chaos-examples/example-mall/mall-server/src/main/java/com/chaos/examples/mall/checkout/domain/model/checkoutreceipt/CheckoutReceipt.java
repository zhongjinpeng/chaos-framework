package com.chaos.examples.mall.checkout.domain.model.checkoutreceipt;

import com.chaos.domain.model.DomainException;
import com.chaos.domain.model.ValueObject;
import java.math.BigDecimal;
import java.util.Objects;

/**
 * 结算计价凭据领域值对象。
 *
 * @param orderNo 结算订单号
 * @param skuCode 商品编码
 * @param quantity 购买数量
 * @param unitPrice 商品单价
 * @param originalAmount 原始商品总金额
 * @author Michael
 * @since 1.0.0
 */
public record CheckoutReceipt(
        String orderNo,
        String skuCode,
        int quantity,
        BigDecimal unitPrice,
        BigDecimal originalAmount
) implements ValueObject {

    public CheckoutReceipt {
        if (orderNo == null || orderNo.isBlank()) {
            throw new DomainException("orderNo must not be blank");
        }
        if (skuCode == null || skuCode.isBlank()) {
            throw new DomainException("skuCode must not be blank");
        }
        if (quantity <= 0) {
            throw new DomainException("quantity must be greater than 0");
        }
        Objects.requireNonNull(unitPrice, "unitPrice must not be null");
        if (unitPrice.signum() <= 0) {
            throw new DomainException("unitPrice must be greater than 0");
        }
        Objects.requireNonNull(originalAmount, "originalAmount must not be null");
    }

    /**
     * 计算结算原始总价并创建领域凭据。
     */
    public static CheckoutReceipt create(String orderNo, String skuCode, int quantity, BigDecimal unitPrice) {
        if (unitPrice == null || unitPrice.signum() <= 0) {
            throw new DomainException("unitPrice must be greater than 0");
        }
        BigDecimal total = unitPrice.multiply(BigDecimal.valueOf(quantity));
        return new CheckoutReceipt(orderNo, skuCode, quantity, unitPrice, total);
    }
}
