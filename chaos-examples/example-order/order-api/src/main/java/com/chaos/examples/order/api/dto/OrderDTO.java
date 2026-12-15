package com.chaos.examples.order.api.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单跨服务传输对象（DTO）。
 *
 * <p>使用基础类型（如 {@code String status}）而非服务内部领域枚举，避免契约演进时破坏消费方反序列化。
 * 状态的合法取值由本类的 {@code STATUS_*} 常量发布，消费方必须引用常量或 {@link #canceled()} 等判断方法，
 * 禁止自行拼写状态字面量（拼写不一致会让业务规则静默失效）。</p>
 *
 * @param id 订单 ID
 * @param orderNo 订单编号
 * @param tenantId 租户 ID
 * @param buyerId 买家 ID
 * @param amount 订单金额
 * @param status 订单状态，取值见 {@code STATUS_*} 常量；服务端新增状态时消费方可能收到未知值，应按未知状态处理
 * @param createdAt 创建时间
 * @author Michael
 * @since 1.0.0
 */
public record OrderDTO(
        Long id,
        String orderNo,
        String tenantId,
        String buyerId,
        BigDecimal amount,
        String status,
        LocalDateTime createdAt
) {

    /**
     * 订单已创建、待支付。
     */
    public static final String STATUS_CREATED = "CREATED";

    /**
     * 订单已支付。
     */
    public static final String STATUS_PAID = "PAID";

    /**
     * 订单已取消，不可再支付或发起售后。
     */
    public static final String STATUS_CANCELED = "CANCELED";

    /**
     * 判断订单是否已取消。
     *
     * @return 状态为 {@link #STATUS_CANCELED} 时返回 {@code true}
     */
    public boolean canceled() {
        return STATUS_CANCELED.equals(status);
    }
}
