package com.chaos.web.ratelimit;

import com.chaos.core.ratelimit.RateLimitFailurePolicy;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Web 接口限流注解。
 *
 * @author Michael
 * @since 1.0.0
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimit {

    /**
     * 当前接口每秒允许的请求数；小于等于 0 时使用全局默认值。
     */
    int permitsPerSecond() default -1;

    /**
     * 统计窗口内允许的请求数，与 {@link #window()} 搭配表达“每分钟 5 次”“每小时 20 次”这类配额；
     * 小于等于 0 时取 {@link #permitsPerSecond()}，再取全局默认值。
     *
     * @since 4.4.0
     */
    int permits() default -1;

    /**
     * 统计窗口，例如 {@code 30s}、{@code 5m}、{@code 1h} 或 ISO-8601 的 {@code PT1M}；为空时按 1 秒。
     * 最长 1 天。发短信验证码这类接口应写成 {@code @RateLimit(permits = 5, window = "1m")}。
     *
     * @since 4.4.0
     */
    String window() default "";

    /**
     * 限流存储（如 Redis）不可用时本接口放行还是拒绝；默认跟随 {@code chaos.web.rate-limit.fail-open}。
     * 登录、验证码、支付等防刷接口应设为 {@link RateLimitFailurePolicy#REJECT}。
     *
     * @since 4.4.0
     */
    RateLimitFailurePolicy onError() default RateLimitFailurePolicy.DEFAULT;

    /**
     * 限流隔离维度，默认按当前上下文自动推断（已认证用户优先按 {@code USER}，仅租户上下文按 {@code TENANT}，匿名按 {@code IP}）。
     */
    Dimension dimension() default Dimension.AUTO;

    /**
     * Web 限流维度枚举。
     */
    enum Dimension {
        /**
         * 按上下文自动识别（{@code user} / {@code tenant} / {@code ip}，自定义解析器为 {@code custom}）。
         */
        AUTO,
        /**
         * 按客户端 IP 维度。
         */
        IP,
        /**
         * 按登录用户维度。
         */
        USER,
        /**
         * 按租户维度。
         */
        TENANT
    }
}
