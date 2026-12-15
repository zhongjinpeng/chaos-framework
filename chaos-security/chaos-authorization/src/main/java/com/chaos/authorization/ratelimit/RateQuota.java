package com.chaos.authorization.ratelimit;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.convert.DurationStyle;

/**
 * 单个限流维度的配额：窗口内最多 {@code limit} 次，配置写成一行 {@code <次数>/<窗口>}，例如 {@code 10/1m}、{@code 60/1h}。
 *
 * <p>窗口使用 Spring Boot 的 Duration 简写（{@code 30s}、{@code 1m}、{@code 1h}）；{@code 0}、空字符串或次数小于等于 0
 * 表示关闭该维度。Spring 通过静态 {@link #valueOf(String)} 完成字符串到配额的转换。</p>
 *
 * @author Michael
 * @since 2.0.0
 */
public final class RateQuota {

    /**
     * 关闭状态的配额。
     */
    public static final RateQuota UNLIMITED = new RateQuota(0, Duration.ofMinutes(1));

    private final int limit;

    private final Duration window;

    /**
     * 创建指定次数与窗口的配额。
     *
     * @param limit 窗口内次数，小于等于 0 表示关闭
     * @param window 统计窗口
     */
    public RateQuota(int limit, Duration window) {
        this.limit = limit;
        this.window = window == null ? Duration.ofMinutes(1) : window;
    }

    /**
     * 解析 {@code <次数>/<窗口>} 形式的配额。
     *
     * @param value 配额文本，例如 {@code 10/1m}；{@code 0} 或空白表示关闭
     * @return 配额
     * @throws IllegalArgumentException 格式不合法时抛出
     */
    public static RateQuota valueOf(String value) {
        if (value == null || value.isBlank()) {
            return UNLIMITED;
        }
        String text = value.trim();
        int slash = text.indexOf('/');
        if (slash < 0) {
            int limit = parseLimit(text, value);
            if (limit <= 0) {
                return UNLIMITED;
            }
            throw invalid(value);
        }
        int limit = parseLimit(text.substring(0, slash).trim(), value);
        String windowText = text.substring(slash + 1).trim();
        Duration window;
        try {
            window = DurationStyle.detectAndParse(windowText);
        } catch (IllegalArgumentException ex) {
            throw invalid(value);
        }
        if (window.isZero() || window.isNegative()) {
            throw invalid(value);
        }
        return new RateQuota(limit, window);
    }

    private static int parseLimit(String text, String original) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            throw invalid(original);
        }
    }

    private static IllegalArgumentException invalid(String value) {
        return new IllegalArgumentException("Invalid rate quota '" + value
                + "', expected <limit>/<window> such as 10/1m, or 0 to disable");
    }

    /**
     * 是否启用该维度。
     *
     * @return 次数大于 0 且窗口为正时返回 {@code true}
     */
    public boolean isActive() {
        return limit > 0 && !window.isZero() && !window.isNegative();
    }

    public int getLimit() {
        return limit;
    }

    public Duration getWindow() {
        return window;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof RateQuota quota)) {
            return false;
        }
        return limit == quota.limit && window.equals(quota.window);
    }

    @Override
    public int hashCode() {
        return Objects.hash(limit, window);
    }

    /**
     * 返回可写回配置文件的 {@code <次数>/<窗口>} 文本。
     */
    @Override
    public String toString() {
        return isActive() ? limit + "/" + DurationStyle.SIMPLE.print(window) : "0";
    }
}
