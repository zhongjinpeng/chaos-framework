package com.chaos.ai.tool;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 工具参数说明。没有该注解时参数名取自编译信息（需要 {@code -parameters}，{@code chaos-boot-parent} 已开启），
 * 视为必填且没有说明。
 *
 * @author Michael
 * @since 4.1.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface AiToolParam {

    /**
     * 参数名，默认取方法参数名。
     */
    String name() default "";

    /**
     * 参数说明。
     */
    String description() default "";

    /**
     * 是否必填。
     */
    boolean required() default true;
}
