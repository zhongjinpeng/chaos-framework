package com.chaos.core.number;

import com.chaos.core.annotation.Beta;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * 业务单号规则：{@code 前缀 + 日期 + 定长流水}，如 {@code ORD + 20261205 + 000123}。
 *
 * @param code 规则编码，如 {@code order}
 * @param prefix 前缀，可为空串
 * @param datePattern 日期格式，如 {@code yyyyMMdd}；为空串表示不含日期
 * @param sequenceLength 流水位数，不足左补 0；超出时按实际位数输出（不截断、不重复）
 * @param reset 流水重置周期
 * @param tenantScoped 是否按租户分别计数（不同租户可以出现相同单号）
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record BusinessNumberRule(
        String code,
        String prefix,
        String datePattern,
        int sequenceLength,
        ResetPeriod reset,
        boolean tenantScoped) {

    /**
     * 流水重置周期。
     */
    public enum ResetPeriod {
        /** 从不重置。 */
        NEVER,
        /** 每天重置。 */
        DAILY,
        /** 每月重置。 */
        MONTHLY,
        /** 每年重置。 */
        YEARLY
    }

    /**
     * 校验规则。
     */
    public BusinessNumberRule {
        if (code == null || !code.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("business number rule code must match [A-Za-z0-9_-]+: " + code);
        }
        prefix = prefix == null ? "" : prefix;
        datePattern = datePattern == null ? "" : datePattern;
        if (!datePattern.isEmpty()) {
            DateTimeFormatter.ofPattern(datePattern);
        }
        if (sequenceLength < 1 || sequenceLength > 18) {
            throw new IllegalArgumentException("sequenceLength must be between 1 and 18: " + code);
        }
        Objects.requireNonNull(reset, "reset must not be null");
    }
}
