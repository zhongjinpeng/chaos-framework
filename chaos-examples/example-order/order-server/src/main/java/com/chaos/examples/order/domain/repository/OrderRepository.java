package com.chaos.examples.order.domain.repository;

import com.chaos.domain.repository.Repository;
import com.chaos.examples.order.domain.model.order.Order;

/**
 * 订单聚合仓储（写模型）。
 *
 * <p>继承框架 {@link Repository} 的集合语义：{@code findById} 加载聚合根，{@code save} 持久化聚合根并把
 * 主键、创建时间与乐观锁版本号回填到传入的同一个聚合实例上（不返回新对象）。
 * 仓储不暴露读模型；分页查询等读场景见应用层的 {@code OrderQueryRepository}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface OrderRepository extends Repository<Order, Long> {
}
