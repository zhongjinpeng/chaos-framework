package com.chaos.examples.order.application.port;

import com.chaos.core.result.PageResult;
import com.chaos.examples.order.application.query.OrderPageQuery;
import com.chaos.examples.order.application.result.OrderResult;
import java.util.Optional;

/**
 * 订单查询端口（读模型）。
 *
 * <p>读写分离：查询直接返回读模型，不经过聚合根，避免为展示需求污染领域模型。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface OrderQueryRepository {

    /**
     * 分页查询当前租户订单，租户条件由 MyBatis 多租户插件追加。
     *
     * @param query 分页参数
     * @return 订单读模型分页结果
     */
    PageResult<OrderResult> pageOrders(OrderPageQuery query);

    /**
     * 按订单编号查询订单摘要。
     *
     * @param orderNo 订单编号
     * @return 订单读模型（不存在时为空）
     */
    Optional<OrderResult> findByOrderNo(String orderNo);
}
