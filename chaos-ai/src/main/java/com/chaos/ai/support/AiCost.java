package com.chaos.ai.support;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 一次模型调用的估算费用。
 *
 * @param amount   金额
 * @param currency 币种（ISO 4217）
 * @author Michael
 * @since 4.4.0
 */
public record AiCost(BigDecimal amount, String currency) {

    public AiCost {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
    }
}
