package com.chaos.domain.model;

/**
 * 强类型领域标识符（Typed Identifier）契约。
 *
 * <p>用于将原始 {@code Long}/{@code String} 主键包装为强类型值对象（例如 {@code OrderId}、{@code TenantId}），
 * 防止不同聚合的主键在方法调用时发生顺序混淆。</p>
 *
 * @param <T> 底层原始值类型
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface Identifier<T> extends ValueObject {

    /**
     * 返回底层原始标识值。
     *
     * @return 非空原始标识值
     */
    T value();
}
