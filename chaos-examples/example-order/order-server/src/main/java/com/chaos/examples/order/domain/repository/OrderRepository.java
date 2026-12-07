package com.chaos.examples.order.domain.repository;

import com.chaos.examples.order.domain.model.Order;
import java.util.Optional;

/**
 * 订单聚合仓储（写模型）。
 *
 * <p>仓储只接收和返回聚合根，不暴露读模型；分页查询等读场景见应用层的 {@code OrderQueryRepository}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface OrderRepository {

    /**
     * 保存或更新订单聚合根，并回填主键、审计字段与乐观锁版本号。
     *
     * @param order 订单聚合根
     * @return 已持久化的订单聚合根
     */
    Order save(Order order);

    /**
     * 按主键加载订单聚合根。
     *
     * @param id 订单主键
     * @return 订单聚合根（不存在时为空）
     */
    Optional<Order> findById(Long id);
}
