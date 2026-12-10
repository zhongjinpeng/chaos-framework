package com.chaos.examples.order.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.chaos.core.result.PageResult;
import com.chaos.examples.order.application.port.OrderQueryRepository;
import com.chaos.examples.order.application.query.OrderPageQuery;
import com.chaos.examples.order.application.result.OrderResult;
import com.chaos.examples.order.infrastructure.persistence.converter.OrderConverter;
import com.chaos.examples.order.infrastructure.persistence.mapper.OrderMapper;
import com.chaos.examples.order.infrastructure.persistence.po.OrderPO;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 基于 MyBatis Plus 的订单查询端口实现（读模型）。
 *
 * <p>直接把持久化对象转换为读模型 {@link OrderResult}，不还原聚合根；写模型见 {@link OrderRepositoryImpl}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Repository
public class OrderQueryRepositoryImpl implements OrderQueryRepository {

    private final OrderMapper orderMapper;

    /**
     * 创建订单查询仓储。
     */
    public OrderQueryRepositoryImpl(OrderMapper orderMapper) {
        this.orderMapper = orderMapper;
    }

    /**
     * 分页查询；单页上限由 chaos.mybatis.pagination.max-limit 兜底。
     */
    @Override
    public PageResult<OrderResult> pageOrders(OrderPageQuery query) {
        Page<OrderPO> page = orderMapper.selectPage(
                Page.of(query.current(), query.size()),
                new LambdaQueryWrapper<OrderPO>().orderByDesc(OrderPO::getId)
        );
        List<OrderResult> records = page.getRecords().stream().map(OrderConverter::toResult).toList();
        return new PageResult<>(records, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public Optional<OrderResult> findByOrderNo(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return Optional.empty();
        }
        // (tenant_id, order_no) 有唯一约束，租户条件由多租户插件追加，因此最多一条，不需要 LIMIT
        OrderPO orderPO = orderMapper.selectOne(new LambdaQueryWrapper<OrderPO>().eq(OrderPO::getOrderNo, orderNo));
        return Optional.ofNullable(orderPO).map(OrderConverter::toResult);
    }
}
