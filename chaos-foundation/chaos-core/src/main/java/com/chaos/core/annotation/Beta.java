package com.chaos.core.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记首版、仍可能调整的公开 API：后续 MINOR 版本可能做不兼容修改，API 兼容检查（japicmp）不检查标注的类型。
 *
 * <p>业务可以使用，但升级框架时需要阅读 CHANGELOG 中对应能力的变更说明。能力经过生产验证、接口稳定后移除本注解。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD})
public @interface Beta {
}
