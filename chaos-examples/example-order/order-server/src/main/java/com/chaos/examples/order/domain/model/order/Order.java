package com.chaos.examples.order.domain.model.order;

import com.chaos.examples.order.domain.event.OrderCreatedEvent;
import com.chaos.domain.model.AggregateRoot;
import com.chaos.domain.model.DomainException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 订单聚合根。
 *
 * <p>业务规则（金额必须为正、新订单状态为 CREATED）集中在聚合内部，应用服务只负责编排。
 * 创建订单时注册 {@link OrderCreatedEvent}，由应用服务在同一事务内写入 outbox。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class Order extends AggregateRoot<Long> {

    private Long id;

    private final String orderNo;

    private final String tenantId;

    private final String buyerId;

    private final BigDecimal amount;

    private OrderStatus status;

    private LocalDateTime createdAt;

    private Order(Long id, String orderNo, String tenantId, String buyerId, BigDecimal amount, OrderStatus status,
                  LocalDateTime createdAt, Long version) {
        this.id = id;
        this.orderNo = requireText(orderNo, "orderNo");
        this.tenantId = requireText(tenantId, "tenantId");
        this.buyerId = requireText(buyerId, "buyerId");
        this.amount = Objects.requireNonNull(amount, "amount must not be null");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.createdAt = createdAt;
        if (version != null) {
            assignVersion(version);
        }
    }

    /**
     * 创建新订单并注册订单创建事件。
     *
     * @throws DomainException 金额不大于 0 或必填字段为空
     */
    public static Order create(String orderNo, String tenantId, String buyerId, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new DomainException("order amount must be greater than 0");
        }
        Order order = new Order(null, orderNo, tenantId, buyerId, amount, OrderStatus.CREATED, null, 0L);
        order.registerEvent(OrderCreatedEvent.of(orderNo, tenantId, buyerId, amount, Instant.now()));
        return order;
    }

    /**
     * 从持久化数据还原订单，不产生领域事件。
     */
    public static Order restore(Long id, String orderNo, String tenantId, String buyerId, BigDecimal amount,
                                OrderStatus status, LocalDateTime createdAt) {
        return restore(id, orderNo, tenantId, buyerId, amount, status, createdAt, null);
    }

    /**
     * 从持久化数据还原订单（携带乐观锁版本号），不产生领域事件。
     */
    public static Order restore(Long id, String orderNo, String tenantId, String buyerId, BigDecimal amount,
                                OrderStatus status, LocalDateTime createdAt, Long version) {
        return new Order(id, orderNo, tenantId, buyerId, amount, status, createdAt, version);
    }

    /**
     * 完成订单支付，仅允许处于 {@link OrderStatus#CREATED} 状态的订单执行支付。
     *
     * @throws DomainException 订单当前状态不允许支付时抛出
     */
    public void pay() {
        if (this.status != OrderStatus.CREATED) {
            throw new DomainException("only CREATED order can be paid, current status: " + this.status);
        }
        this.status = OrderStatus.PAID;
    }

    /**
     * 取消订单；已支付订单禁止直接取消，已取消订单保持幂等。
     *
     * @throws DomainException 已支付订单不允许取消时抛出
     */
    public void cancel() {
        if (this.status == OrderStatus.PAID) {
            throw new DomainException("paid order cannot be canceled");
        }
        this.status = OrderStatus.CANCELED;
    }

    /**
     * 持久化后回填主键和创建时间。
     */
    public void markPersisted(Long id, LocalDateTime createdAt) {
        markPersisted(id, createdAt, version());
    }

    /**
     * 持久化后回填主键、创建时间和最新乐观锁版本号。
     */
    public void markPersisted(Long id, LocalDateTime createdAt, Long version) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.createdAt = createdAt;
        if (version != null) {
            assignVersion(version);
        }
    }

    @Override
    public Long id() {
        return id;
    }

    public String orderNo() {
        return orderNo;
    }

    public String tenantId() {
        return tenantId;
    }

    public String buyerId() {
        return buyerId;
    }

    public BigDecimal amount() {
        return amount;
    }

    public OrderStatus status() {
        return status;
    }

    public LocalDateTime createdAt() {
        return createdAt;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new DomainException(name + " must not be blank");
        }
        return value;
    }
}
