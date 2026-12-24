package com.chaos.web.reactive.ratelimit;

import com.chaos.core.ratelimit.RateLimitFailurePolicy;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * WebFlux 控制器接口级限流注解，由 {@link ReactiveRateLimitWebFilter} 读取。
 *
 * <p>未标注的接口按 {@code chaos.web.rate-limit.default-permits-per-second} 限流；标注后可以单独指定阈值、
 * 统计窗口和限流存储不可用时的处理策略。方法上的注解优先于类上的注解。计数维度不变：已认证按租户加用户，
 * 匿名按客户端 IP。函数式路由（RouterFunction）没有处理方法，不支持本注解。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@Documented
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimit {

    /**
     * 当前接口每秒允许的请求数；小于等于 0 时使用全局默认值。
     */
    int permitsPerSecond() default -1;

    /**
     * 统计窗口内允许的请求数，与 {@link #window()} 搭配表达“每分钟 5 次”这类配额；
     * 小于等于 0 时取 {@link #permitsPerSecond()}，再取全局默认值。
     */
    int permits() default -1;

    /**
     * 统计窗口，例如 {@code 30s}、{@code 5m}、{@code 1h} 或 ISO-8601 的 {@code PT1M}；为空时按 1 秒。最长 1 天。
     */
    String window() default "";

    /**
     * 限流存储（如 Redis）不可用时本接口放行还是拒绝；默认跟随 {@code chaos.web.rate-limit.fail-open}。
     */
    RateLimitFailurePolicy onError() default RateLimitFailurePolicy.DEFAULT;
}
