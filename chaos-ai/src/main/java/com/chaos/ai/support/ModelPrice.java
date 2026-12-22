package com.chaos.ai.support;

import com.chaos.ai.TokenUsage;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 模型单价，按每百万 token 计。
 *
 * <p>只支持固定单价。按上下文长度阶梯计价、按时段折扣的模型请填写常用档位，结果是估算值，以厂商账单为准。</p>
 *
 * @param currency         币种，例如 {@code CNY}、{@code USD}
 * @param inputPerMillion  输入单价
 * @param outputPerMillion 输出单价
 * @param cachedInputPerMillion 命中缓存的输入单价，{@code null} 表示与输入单价相同
 * @author Michael
 * @since 4.4.0
 */
public record ModelPrice(String currency, BigDecimal inputPerMillion, BigDecimal outputPerMillion,
                         BigDecimal cachedInputPerMillion) {

    public ModelPrice {
        if (currency == null || !currency.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("currency must be a 3-letter ISO 4217 code: " + currency);
        }
        requireNonNegative(inputPerMillion, "inputPerMillion");
        requireNonNegative(outputPerMillion, "outputPerMillion");
        cachedInputPerMillion = cachedInputPerMillion == null ? inputPerMillion : cachedInputPerMillion;
        requireNonNegative(cachedInputPerMillion, "cachedInputPerMillion");
    }

    /**
     * 计算一次调用的费用。
     */
    public AiCost cost(TokenUsage usage) {
        long cached = Math.min(usage.cacheReadTokens(), usage.inputTokens());
        BigDecimal amount = inputPerMillion.multiply(BigDecimal.valueOf(usage.inputTokens() - cached))
                .add(cachedInputPerMillion.multiply(BigDecimal.valueOf(cached)))
                .add(outputPerMillion.multiply(BigDecimal.valueOf(usage.outputTokens())))
                .movePointLeft(6);
        return new AiCost(amount.stripTrailingZeros(), currency);
    }

    private static void requireNonNegative(BigDecimal value, String name) {
        if (Objects.requireNonNull(value, name).signum() < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }
}
