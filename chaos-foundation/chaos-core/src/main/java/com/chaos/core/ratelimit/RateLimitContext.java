package com.chaos.core.ratelimit;

import java.time.Duration;

/**
 * 限流上下文。
 *
 * <p>默认统计窗口为 1 秒，此时 {@code permitsPerSecond} 即每秒许可数；通过 {@link #perWindow(String, int, Duration)}
 * 可以表达"每分钟 5 次""每小时 20 次"这类长窗口配额，此时 {@code permitsPerSecond} 表示<b>每个窗口</b>内的许可数
 * （同 {@link #permits()}）。不识别窗口的旧实现会按 1 秒窗口处理，只会更宽松，不会误拒。</p>
 *
 * @param key 限流 key
 * @param permitsPerSecond 窗口内许可数（默认窗口 1 秒时即每秒许可数）
 * @param window 统计窗口，为空或非正数时按 1 秒处理
 * @author Michael
 * @since 1.0.0
 */
public record RateLimitContext(String key, int permitsPerSecond, Duration window) {

    /**
     * 默认统计窗口：1 秒。
     */
    public static final Duration DEFAULT_WINDOW = Duration.ofSeconds(1);

    /**
     * 规范化统计窗口。
     */
    public RateLimitContext {
        window = window == null || window.isZero() || window.isNegative() ? DEFAULT_WINDOW : window;
    }

    /**
     * 创建 1 秒窗口的限流上下文。
     *
     * @param key 限流 key
     * @param permitsPerSecond 每秒许可数
     */
    public RateLimitContext(String key, int permitsPerSecond) {
        this(key, permitsPerSecond, DEFAULT_WINDOW);
    }

    /**
     * 创建指定统计窗口的限流上下文。
     *
     * @param key 限流 key
     * @param permits 窗口内许可数
     * @param window 统计窗口
     * @return 限流上下文
     */
    public static RateLimitContext perWindow(String key, int permits, Duration window) {
        return new RateLimitContext(key, permits, window);
    }

    /**
     * 窗口内许可数。
     */
    public int permits() {
        return permitsPerSecond;
    }

    /**
     * 是否使用默认 1 秒窗口。
     */
    public boolean isDefaultWindow() {
        return DEFAULT_WINDOW.equals(window);
    }
}
