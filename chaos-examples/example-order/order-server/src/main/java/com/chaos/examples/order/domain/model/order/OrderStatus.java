package com.chaos.examples.order.domain.model.order;

import com.chaos.domain.model.DomainException;

/**
 * 订单状态。
 *
 * <p>每个状态携带稳定的业务编码 {@link #code()}：持久化列与对外契约（order-api {@code OrderDTO.STATUS_*}）都只使用编码，
 * 不依赖 Java 枚举常量名，重命名枚举常量不会破坏库内存量数据或消费方。编码与 1.0.0 起库内存储的值保持一致。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public enum OrderStatus {

    /**
     * 已创建，等待履约。
     */
    CREATED("CREATED"),

    /**
     * 已完成。
     */
    PAID("PAID"),

    /**
     * 已取消。
     */
    CANCELED("CANCELED");

    private final String code;

    OrderStatus(String code) {
        this.code = code;
    }

    /**
     * 返回稳定的状态编码。
     *
     * @return 状态编码
     */
    public String code() {
        return code;
    }

    /**
     * 按状态编码解析订单状态。
     *
     * @param code 状态编码
     * @return 订单状态
     * @throws DomainException 编码为空或未知时抛出
     */
    public static OrderStatus fromCode(String code) {
        for (OrderStatus status : values()) {
            if (status.code.equals(code)) {
                return status;
            }
        }
        throw new DomainException("unknown order status code: " + code);
    }
}
