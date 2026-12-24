package com.chaos.core.ratelimit;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * 解析注解里书写的限流统计窗口。
 *
 * <p>支持简写 {@code 500ms}、{@code 30s}、{@code 5m}、{@code 1h}、{@code 1d} 和 ISO-8601（{@code PT1M}）。
 * 注解属性只能是常量字符串，所以窗口用文本表达。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class RateLimitWindows {

    /**
     * 允许的最长窗口：超过一天的配额应当由业务计数实现，而不是限流器。
     */
    public static final Duration MAX_WINDOW = Duration.ofDays(1);

    private RateLimitWindows() {
    }

    /**
     * 解析统计窗口。
     *
     * @param text 窗口文本；为空表示默认 1 秒窗口
     * @return 统计窗口
     * @throws IllegalArgumentException 文本无法识别，或窗口不在 (0, 1 天] 内
     */
    public static Duration parse(String text) {
        if (text == null || text.isBlank()) {
            return RateLimitContext.DEFAULT_WINDOW;
        }
        String value = text.trim().toLowerCase(Locale.ROOT);
        Duration window;
        try {
            window = value.startsWith("p") ? Duration.parse(text.trim()) : parseSimple(value);
        } catch (DateTimeParseException | NumberFormatException ex) {
            throw new IllegalArgumentException("无法识别的限流窗口: " + text + "，示例：30s、5m、1h、PT1M", ex);
        }
        if (window.isZero() || window.isNegative() || window.compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("限流窗口必须大于 0 且不超过 1 天: " + text);
        }
        return window;
    }

    /**
     * 结合注解上的三个数值得出窗口内许可数。
     *
     * @param permits 窗口内许可数，小于等于 0 表示未指定
     * @param permitsPerSecond 每秒许可数，小于等于 0 表示未指定
     * @param defaultPermits 全局默认许可数
     * @return 生效的许可数：优先 {@code permits}，其次 {@code permitsPerSecond}，最后默认值
     */
    public static int effectivePermits(int permits, int permitsPerSecond, int defaultPermits) {
        if (permits > 0) {
            return permits;
        }
        return permitsPerSecond > 0 ? permitsPerSecond : defaultPermits;
    }

    private static Duration parseSimple(String value) {
        if (value.endsWith("ms")) {
            return Duration.ofMillis(Long.parseLong(value.substring(0, value.length() - 2).trim()));
        }
        long amount = Long.parseLong(value.substring(0, value.length() - 1).trim());
        return switch (value.charAt(value.length() - 1)) {
            case 's' -> Duration.ofSeconds(amount);
            case 'm' -> Duration.ofMinutes(amount);
            case 'h' -> Duration.ofHours(amount);
            case 'd' -> Duration.ofDays(amount);
            default -> throw new NumberFormatException("unknown unit");
        };
    }
}
