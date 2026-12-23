package com.chaos.audit.operation;

import com.chaos.core.annotation.Beta;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 记录业务操作日志：谁、什么时候、对什么做了什么、结果如何，写入审计事件 {@code operation.<module>.<action>}。
 *
 * <p>标注在应用服务（或 Controller）的方法上。描述是模板，{@code #{...}} 中可以引用方法参数名、
 * {@code #result}（返回值）与 {@code #error}（异常），例如：</p>
 * <pre>
 * &#64;OperationLog(module = "order", action = "cancel", description = "取消订单 #{#command.orderNo()}，原因：#{#command.reason()}")
 * </pre>
 * <p>模板只能读取数据、调用实例方法，不能引用类型或创建对象；求值失败时记录原始模板，不影响业务。
 * 实体标注了 {@code @TrackChanges} 时，方法内对它的新增、修改、删除会记录到日志的 {@code changes} 属性。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface OperationLog {

    /**
     * 业务模块，如 {@code order}。
     *
     * @return 模块
     */
    String module();

    /**
     * 操作，如 {@code cancel}。
     *
     * @return 操作
     */
    String action();

    /**
     * 操作描述模板。
     *
     * @return 模板
     */
    String description() default "";

    /**
     * 操作对象类型，如 {@code order}，用于按对象查询日志。
     *
     * @return 对象类型
     * @since 4.4.0
     */
    String targetType() default "";

    /**
     * 操作对象标识模板，写法与 {@link #description()} 相同，如 {@code #{#command.orderNo()}}；新建操作可引用 {@code #result}。
     * 求值失败或结果为空时不记录。原样写入、不脱敏，不要引用手机号等敏感信息。
     *
     * @return 对象标识模板
     * @since 4.4.0
     */
    String targetId() default "";

    /**
     * 是否记录方法内的数据变更（需要实体标注 {@code @TrackChanges}）。
     *
     * @return 记录时返回 {@code true}
     */
    boolean recordChanges() default true;
}
