package com.chaos.examples.order.infrastructure.persistence.converter;

import com.chaos.examples.order.application.result.OrderResult;
import com.chaos.examples.order.domain.model.order.Order;
import com.chaos.examples.order.domain.model.order.OrderStatus;
import com.chaos.examples.order.infrastructure.persistence.po.OrderPO;

/**
 * 订单领域对象与持久化对象转换器。
 *
 * <p>状态在此处完成领域枚举与持久化编码之间的映射：写入用 {@link OrderStatus#code()}，
 * 读取用 {@link OrderStatus#fromCode(String)}；读模型直接透传库内编码，不经过领域枚举。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class OrderConverter {

    private OrderConverter() {
    }

    /**
     * 聚合根转持久化对象。
     */
    public static OrderPO toPO(Order order) {
        OrderPO orderPO = new OrderPO();
        orderPO.setId(order.id());
        orderPO.setOrderNo(order.orderNo());
        orderPO.setTenantId(order.tenantId());
        orderPO.setBuyerId(order.buyerId());
        orderPO.setAmount(order.amount());
        orderPO.setStatus(order.status().code());
        orderPO.setVersion(order.version());
        orderPO.setCreatedAt(order.createdAt());
        return orderPO;
    }

    /**
     * 持久化对象还原为领域聚合根。
     */
    public static Order toDomain(OrderPO orderPO) {
        return Order.restore(
                orderPO.getId(),
                orderPO.getOrderNo(),
                orderPO.getTenantId(),
                orderPO.getBuyerId(),
                orderPO.getAmount(),
                OrderStatus.fromCode(orderPO.getStatus()),
                orderPO.getCreatedAt(),
                orderPO.getVersion()
        );
    }

    /**
     * 持久化对象转读模型结果。
     */
    public static OrderResult toResult(OrderPO orderPO) {
        return new OrderResult(
                orderPO.getId(),
                orderPO.getOrderNo(),
                orderPO.getTenantId(),
                orderPO.getBuyerId(),
                orderPO.getAmount(),
                orderPO.getStatus(),
                orderPO.getCreatedAt()
        );
    }
}
