package com.chaos.core.ratelimit;

/**
 * 限流上下文。
 *
 * @param key 限流 key
 * @param permitsPerSecond 每秒许可数
 * @author Michael
 * @since 1.0.0
 */
public record RateLimitContext(String key, int permitsPerSecond) {
}
