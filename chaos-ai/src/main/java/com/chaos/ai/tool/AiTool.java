package com.chaos.ai.tool;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 把一个方法暴露给模型作为工具。方法所在的 Spring Bean 会被自动发现，经代理调用，{@code @Transactional}、
 * 权限注解等照常生效；工具在发起对话的用户上下文中执行。
 *
 * <pre>
 * &#64;AiTool(description = "按订单号查询订单状态")
 * public OrderStatus orderStatus(&#64;AiToolParam(description = "订单号") String orderNo) { ... }
 *
 * &#64;AiTool(description = "取消订单", confirm = true)
 * public void cancelOrder(String orderNo, &#64;AiToolParam(required = false) String reason) { ... }
 * </pre>
 *
 * <p>参数由模型生成，不可信：工具内部要按当前用户做权限校验，不要因为“是模型调的”就放宽。
 * 有副作用的操作（下单、退款、删除、发消息）应设置 {@link #confirm()}，由用户确认后才执行。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface AiTool {

    /**
     * 工具名称，只能包含字母、数字、下划线和短横线，最长 64 个字符；默认取方法名。全局唯一。
     */
    String name() default "";

    /**
     * 工具说明，模型据此判断何时调用，要写清楚用途、适用场景和返回内容。
     */
    String description();

    /**
     * 是否需要用户确认后才执行。
     */
    boolean confirm() default false;

    /**
     * 登记确认之前执行的检查方法：同一个类上的方法名，参数类型与工具方法完全相同，不能修改数据。
     *
     * <p>检查不通过时抛出 {@link ToolArgumentException} 或 {@code BizException}，原因直接返回给模型，不打扰用户。
     * 它经代理调用，应标注与工具方法相同的权限。只在 {@link #confirm()} 为 {@code true} 时有意义；
     * 不设置时仍会检查必填参数与类型。等待确认期间数据可能变化，工具方法自身的校验不能省略。</p>
     *
     * @since 4.4.0
     */
    String check() default "";
}
