package com.chaos.core.change;

import com.chaos.core.annotation.Beta;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标注在持久化实体上：在 {@code @OperationLog} 范围内对该实体的新增、按主键修改、按主键删除会记录字段级变更，
 * 写入操作日志的 {@code changes} 属性。
 *
 * <p>审计字段（创建人、创建时间、修改人、修改时间）、版本号、逻辑删除标记、租户字段默认不比较。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface TrackChanges {

    /**
     * 实体展示名，如“订单”；为空时使用类名。
     *
     * @return 展示名
     */
    String value() default "";

    /**
     * 额外不比较的字段（Java 属性名），如包含大文本或敏感数据的字段。
     *
     * @return 字段名
     */
    String[] ignore() default {};
}
