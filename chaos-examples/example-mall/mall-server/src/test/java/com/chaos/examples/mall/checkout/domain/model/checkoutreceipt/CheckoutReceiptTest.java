package com.chaos.examples.mall.checkout.domain.model.checkoutreceipt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.domain.model.DomainException;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/**
 * {@link CheckoutReceipt} 值对象不变量测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class CheckoutReceiptTest {

    @Test
    void shouldComputeOriginalAmountFromUnitPriceAndQuantity() {
        CheckoutReceipt receipt = CheckoutReceipt.create("M-001", "SKU-1", 3, new BigDecimal("9.90"));

        assertThat(receipt.originalAmount()).isEqualByComparingTo("29.70");
    }

    @Test
    void shouldRejectInvalidValues() {
        BigDecimal price = BigDecimal.ONE;
        assertThatThrownBy(() -> CheckoutReceipt.create(null, "SKU-1", 1, price)).isInstanceOf(DomainException.class)
                .hasMessageContaining("orderNo");
        assertThatThrownBy(() -> CheckoutReceipt.create(" ", "SKU-1", 1, price)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> CheckoutReceipt.create("M-001", null, 1, price)).isInstanceOf(DomainException.class)
                .hasMessageContaining("skuCode");
        assertThatThrownBy(() -> CheckoutReceipt.create("M-001", "", 1, price)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> CheckoutReceipt.create("M-001", "SKU-1", 0, price)).isInstanceOf(DomainException.class)
                .hasMessageContaining("quantity");
        assertThatThrownBy(() -> CheckoutReceipt.create("M-001", "SKU-1", 1, null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> CheckoutReceipt.create("M-001", "SKU-1", 1, BigDecimal.ZERO))
                .isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> new CheckoutReceipt("M-001", "SKU-1", 1, new BigDecimal("-1"), BigDecimal.ONE))
                .isInstanceOf(DomainException.class);
    }
}
