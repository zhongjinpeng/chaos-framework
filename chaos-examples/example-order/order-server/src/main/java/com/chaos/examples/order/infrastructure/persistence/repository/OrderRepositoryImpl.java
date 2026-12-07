package com.chaos.examples.order.infrastructure.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.result.PageResult;
import com.chaos.examples.order.application.port.OrderQueryRepository;
import com.chaos.examples.order.application.query.OrderPageQuery;
import com.chaos.examples.order.application.result.OrderResult;
import com.chaos.examples.order.domain.model.Order;
import com.chaos.examples.order.domain.repository.OrderRepository;
import com.chaos.examples.order.infrastructure.persistence.converter.OrderConverter;
import com.chaos.examples.order.infrastructure.persistence.mapper.OrderMapper;
import com.chaos.examples.order.infrastructure.persistence.po.OrderPO;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 基于 MyBatis Plus 的订单仓储实现，同时实现写模型仓储和读模型查询端口。
 *
 * @author Michael
 * @since 1.0.0
 */
@Repository
public class OrderRepositoryImpl implements OrderRepository, OrderQueryRepository {

    private final OrderMapper orderMapper;

    /**
     * 创建订单仓储。
     */
    public OrderRepositoryImpl(OrderMapper orderMapper) {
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

    /**
     * 插入或按乐观锁更新订单，并回填主键、审计字段与最新版本号。
     */
    @Override
    public Order save(Order order) {
        OrderPO orderPO = OrderConverter.toPO(order);
        if (order.id() == null) {
            orderMapper.insert(orderPO);
            order.markPersisted(orderPO.getId(), orderPO.getCreatedAt(), orderPO.getVersion());
        } else {
            int updated = orderMapper.updateById(orderPO);
            if (updated == 0) {
                throw new BizException(CommonErrorCode.CONFLICT, "订单并发修改冲突，请刷新后重试");
            }
            order.markPersisted(orderPO.getId(), orderPO.getCreatedAt(), orderPO.getVersion());
        }
        return order;
    }

    /**
     * 按主键查询订单聚合根。
     */
    @Override
    public Optional<Order> findById(Long id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(orderMapper.selectById(id)).map(OrderConverter::toDomain);
    }
}
