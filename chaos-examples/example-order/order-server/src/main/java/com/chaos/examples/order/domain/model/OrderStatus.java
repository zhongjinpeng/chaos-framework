package com.chaos.examples.order.domain.model;

/**
 * 订单状态。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum OrderStatus {

    /**
     * 已创建，等待履约。
     */
    CREATED,

    /**
     * 已完成。
     */
    PAID,

    /**
     * 已取消。
     */
    CANCELED
}
