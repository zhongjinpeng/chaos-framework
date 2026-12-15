package com.chaos.domain.model;

/**
 * DDD 领域工厂（Factory）标记契约。
 *
 * <p>封装复杂聚合根或实体图的创建与重建过程，保证聚合创建完成时即满足全部业务不变量。</p>
 *
 * @param <A> 产出的聚合根类型
 * @author Michael
 * @since 1.0.0
 */
public interface DomainFactory<A extends AggregateRoot<?>> {
}
