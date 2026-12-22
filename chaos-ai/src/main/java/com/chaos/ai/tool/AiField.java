package com.chaos.ai.tool;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 说明工具参数对象或结构化输出类型中的一个字段，写入生成的 JSON Schema 供模型理解。
 *
 * @author Michael
 * @since 4.4.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
public @interface AiField {

    /**
     * 字段说明。
     */
    String description() default "";

    /**
     * 结构化输出时是否必填；为 {@code false} 时允许模型输出 {@code null}。基本类型字段总是必填。
     */
    boolean required() default true;
}
