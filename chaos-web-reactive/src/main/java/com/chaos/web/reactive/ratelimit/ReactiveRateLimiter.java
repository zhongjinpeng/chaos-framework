package com.chaos.web.reactive.ratelimit;

import java.time.Duration;
import reactor.core.publisher.Mono;

/**
 * 非阻塞响应式限流端口。
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface ReactiveRateLimiter {

    /**
     * 尝试申请一次请求许可。
     *
     * @param key 限流键
     * @param permitsPerSecond 每秒允许通过的请求数
     * @return {@code true} 表示放行，{@code false} 表示触发限流
     */
    Mono<Boolean> tryAcquire(String key, int permitsPerSecond);

    /**
     * 按指定统计窗口尝试申请一次请求许可。
     *
     * <p>默认实现不识别窗口，退化为每秒 {@code permits} 次：只会更宽松，不会误拒。
     * 内置的内存、Redis 和阻塞适配实现都已覆盖本方法。</p>
     *
     * @param key 限流键
     * @param permits 窗口内允许通过的请求数
     * @param window 统计窗口
     * @return {@code true} 表示放行，{@code false} 表示触发限流
     * @since 4.4.0
     */
    default Mono<Boolean> tryAcquire(String key, int permits, Duration window) {
        return tryAcquire(key, permits);
    }
}
