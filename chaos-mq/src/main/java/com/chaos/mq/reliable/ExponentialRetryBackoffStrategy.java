package com.chaos.mq.reliable;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 带上限截断与随机抖动（Jitter）的指数退避重试策略。
 *
 * <p>计算公式：{@code min(maxDelay, initialDelay * multiplier^(attempt - 1)) * (1 ± jitterFactor)}，
 * 避免下游消息中间件恢复瞬间大量积压消息同秒齐发造成二次冲击（惊群效应）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ExponentialRetryBackoffStrategy implements RetryBackoffStrategy {

    private final Duration initialDelay;

    private final Duration maxDelay;

    private final double multiplier;

    private final double jitterFactor;

    /**
     * 使用推荐默认参数（初始 2 秒、上限 5 分钟、2 倍递增、±15% 抖动）创建策略。
     */
    public ExponentialRetryBackoffStrategy() {
        this(Duration.ofSeconds(2), Duration.ofMinutes(5), 2.0, 0.15);
    }

    /**
     * 使用自定义参数创建指数退避策略。
     *
     * @param initialDelay 首次重试退避时长
     * @param maxDelay 最大退避时长上限
     * @param multiplier 每次失败递增倍数（至少 {@code 1.0}）
     * @param jitterFactor 随机抖动比例（{@code 0.0} 至 {@code 0.5}）
     */
    public ExponentialRetryBackoffStrategy(
            Duration initialDelay,
            Duration maxDelay,
            double multiplier,
            double jitterFactor) {
        this.initialDelay = initialDelay == null || initialDelay.isNegative() || initialDelay.isZero()
                ? Duration.ofSeconds(2)
                : initialDelay;
        this.maxDelay = maxDelay == null || maxDelay.compareTo(this.initialDelay) < 0
                ? Duration.ofMinutes(5)
                : maxDelay;
        this.multiplier = Math.max(1.0, multiplier);
        this.jitterFactor = Math.max(0.0, Math.min(0.5, jitterFactor));
    }

    @Override
    public Duration nextBackoff(int retryAttempt) {
        int exponent = Math.max(0, Math.min(retryAttempt - 1, 20));
        double rawMillis = initialDelay.toMillis() * Math.pow(multiplier, exponent);
        long cappedMillis = Math.min(maxDelay.toMillis(), Math.round(rawMillis));
        if (jitterFactor <= 0.0) {
            return Duration.ofMillis(Math.max(1L, cappedMillis));
        }
        double jitter = 1.0 + ThreadLocalRandom.current().nextDouble(-jitterFactor, jitterFactor);
        return Duration.ofMillis(Math.max(1L, Math.round(cappedMillis * jitter)));
    }
}
