package com.chaos.domain.model;

/**
 * DDD 值对象（Value Object）标记契约。
 *
 * <p>值对象无独立生命周期标识，通过全部属性值定义相等性，且在创建后必须保持不可变（Immutable）。
 * 推荐使用 Java {@code record} 实现本接口并在紧凑构造器中完成领域不变量校验。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface ValueObject {
}
