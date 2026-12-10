package com.chaos.examples.order.infrastructure.persistence.repository;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.examples.order.domain.model.order.Order;
import com.chaos.examples.order.domain.repository.OrderRepository;
import com.chaos.examples.order.infrastructure.persistence.converter.OrderConverter;
import com.chaos.examples.order.infrastructure.persistence.mapper.OrderMapper;
import com.chaos.examples.order.infrastructure.persistence.po.OrderPO;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 基于 MyBatis Plus 的订单聚合仓储实现（写模型）。
 *
 * <p>读模型查询由 {@link OrderQueryRepositoryImpl} 实现，两者共享同一个 {@link OrderMapper}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Repository
public class OrderRepositoryImpl implements OrderRepository {

    private final OrderMapper orderMapper;

    /**
     * 创建订单聚合仓储。
     */
    public OrderRepositoryImpl(OrderMapper orderMapper) {
        this.orderMapper = orderMapper;
    }

    /**
     * 插入或按乐观锁更新订单，并把主键、创建时间与最新版本号回填到传入的聚合根。
     */
    @Override
    public void save(Order order) {
        OrderPO orderPO = OrderConverter.toPO(order);
        if (order.id() == null) {
            orderMapper.insert(orderPO);
        } else {
            int updated = orderMapper.updateById(orderPO);
            if (updated == 0) {
                throw new BizException(CommonErrorCode.CONFLICT, "订单并发修改冲突，请刷新后重试");
            }
        }
        order.markPersisted(orderPO.getId(), orderPO.getCreatedAt(), orderPO.getVersion());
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
