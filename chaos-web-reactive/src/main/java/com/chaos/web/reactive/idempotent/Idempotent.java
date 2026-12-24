package com.chaos.web.reactive.idempotent;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * WebFlux 响应式控制器方法幂等契约声明注解。
 *
 * <p>配合 {@link ReactiveIdempotentWebFilter} 与 OpenAPI {@code ReactiveResultOperationCustomizer} 使用，
 * 自动在接口文档中声明幂等请求头参数及格式约束。4.4.0 起注解在运行时同样生效：标注的方法强制做幂等校验，
 * 不再依赖客户端是否自觉携带请求头。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Idempotent {

    /**
     * 服务端固定幂等 key；为空时从请求头（默认 {@code Idempotency-Key}）读取。
     *
     * @return 固定幂等 key
     */
    String key() default "";

    /**
     * 请求头是否必填。既用于 OpenAPI 文档的参数约束，也在运行时生效：缺少请求头时返回 400。
     *
     * @return 必填时返回 {@code true}
     */
    boolean requireKey() default true;
}
