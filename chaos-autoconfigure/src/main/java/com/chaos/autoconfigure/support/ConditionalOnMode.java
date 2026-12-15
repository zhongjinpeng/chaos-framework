package com.chaos.autoconfigure.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Conditional;

/**
 * 枚举型配置等于指定模式时生效。
 *
 * <p>与 {@code @ConditionalOnProperty} 不同，比较时忽略大小写、{@code -} 与 {@code _}，与枚举的宽松绑定一致，
 * 避免 {@code client_credentials} 这类写法能绑定成功却不触发装配。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Conditional(OnModeCondition.class)
public @interface ConditionalOnMode {

    /**
     * 配置项全名。
     */
    String property();

    /**
     * 期望的模式。
     */
    String value();
}
