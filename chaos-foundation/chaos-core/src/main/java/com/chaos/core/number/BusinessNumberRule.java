package com.chaos.core.number;

import com.chaos.core.annotation.Beta;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * 业务单号规则：{@code 前缀 + 日期 + 定长流水}，如 {@code ORD + 20261205 + 000123}。
 *
 * @param code 规则编码，如 {@code order}
 * @param prefix 前缀，可为空串
 * @param datePattern 日期格式，如 {@code yyyyMMdd}；为空串表示不含日期。数字字段必须定宽（{@code yyyy}/{@code yy}、
 *                    {@code MM}、{@code dd}、{@code DDD}、{@code HH}、{@code mm}、{@code ss} 等），且粒度不能粗于重置周期：
 *                    {@code DAILY} 需含年月日、{@code MONTHLY} 需含年月、{@code YEARLY} 需含年，{@code NEVER} 不限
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
            try {
                DateTimeFormatter.ofPattern(datePattern);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("business number rule " + code + " has an invalid datePattern '"
                        + datePattern + "': " + ex.getMessage(), ex);
            }
        }
        if (sequenceLength < 1 || sequenceLength > 18) {
            throw new IllegalArgumentException("sequenceLength must be between 1 and 18: " + code);
        }
        Objects.requireNonNull(reset, "reset must not be null");
        validateDatePattern(code, datePattern, reset);
    }

    /**
     * 校验日期格式能区分重置周期内的每一天（月、年），且各数字字段定宽。
     *
     * <p>日期部分与流水拼接后没有分隔符：粒度粗于重置周期时（如每天重置却只有 {@code yyyyMM}），
     * 同一周期标识下不同日期的流水都从 1 开始，必然重号；变宽字段（如 {@code yyyyMd}）会让
     * 2026-1-11 与 2026-11-1 都格式化为 {@code 2026111}，同样重号。基于周的年份 {@code Y} 在跨年周
     * 与自然年不一致、文本字段随 JVM 默认语言变化，因此一并拒绝。</p>
     */
    private static void validateDatePattern(String code, String datePattern, ResetPeriod reset) {
        boolean year = false;
        boolean month = false;
        boolean day = false;
        int length = datePattern.length();
        int i = 0;
        while (i < length) {
            char c = datePattern.charAt(i);
            if (c == '\'') {
                int end = datePattern.indexOf('\'', i + 1);
                while (end >= 0 && end + 1 < length && datePattern.charAt(end + 1) == '\'') {
                    end = datePattern.indexOf('\'', end + 2);
                }
                i = end < 0 ? length : end + 1;
                continue;
            }
            if (c == '[' || c == ']') {
                throw invalidPattern(code, datePattern, "optional sections are not allowed");
            }
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) {
                i++;
                continue;
            }
            int start = i;
            while (i < length && datePattern.charAt(i) == c) {
                i++;
            }
            int count = i - start;
            String field = datePattern.substring(start, i);
            switch (c) {
                case 'y', 'u' -> {
                    requireWidth(code, datePattern, field, count == 2 || count == 4, "yyyy or yy");
                    year = true;
                }
                case 'M', 'L' -> {
                    requireWidth(code, datePattern, field, count == 2, c == 'M' ? "MM" : "LL");
                    month = true;
                }
                case 'd' -> {
                    requireWidth(code, datePattern, field, count == 2, "dd");
                    day = true;
                }
                case 'D' -> {
                    requireWidth(code, datePattern, field, count == 3, "DDD");
                    month = true;
                    day = true;
                }
                case 'H', 'h', 'k', 'K', 'm', 's' -> requireWidth(code, datePattern, field, count == 2,
                        String.valueOf(c).repeat(2));
                case 'S' -> {
                    // 秒的小数部分按字母个数定宽输出
                }
                default -> throw invalidPattern(code, datePattern, "field '" + field
                        + "' is not supported; use fixed-width numeric fields such as yyyy, MM, dd, HH, mm, ss");
            }
        }
        boolean fineEnough = switch (reset) {
            case NEVER -> true;
            case YEARLY -> year;
            case MONTHLY -> year && month;
            case DAILY -> year && month && day;
        };
        if (!fineEnough) {
            throw invalidPattern(code, datePattern, "reset " + reset + " requires the pattern to contain "
                    + switch (reset) {
                        case DAILY -> "year, month and day (e.g. yyyyMMdd)";
                        case MONTHLY -> "year and month (e.g. yyyyMM)";
                        default -> "year (e.g. yyyy)";
                    }
                    + ", otherwise numbers repeat across periods; use reset NEVER for coarser patterns");
        }
    }

    private static void requireWidth(String code, String datePattern, String field, boolean fixed, String expected) {
        if (!fixed) {
            throw invalidPattern(code, datePattern, "field '" + field + "' is not fixed width; use " + expected);
        }
    }

    private static IllegalArgumentException invalidPattern(String code, String datePattern, String reason) {
        return new IllegalArgumentException("business number rule " + code + " has an invalid datePattern '"
                + datePattern + "': " + reason);
    }
}
