package com.chaos.web.ratelimit;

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
