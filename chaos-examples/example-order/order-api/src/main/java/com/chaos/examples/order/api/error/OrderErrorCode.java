package com.chaos.examples.order.api.error;

import com.chaos.core.exception.ErrorCode;

/**
 * 订单服务对外稳定错误码。
 *
 * <p>命名遵循 {@code {服务前缀}_{语义}}，HTTP 状态由语义后缀决定（见 {@code ErrorCodeConventions}）。
 * 错误码一旦发布即为对外契约，只能新增，不得改名或改变含义。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public enum OrderErrorCode implements ErrorCode {

    /**
     * 订单金额不合法（HTTP 400）。
     *
     * <p>产生原因：下单金额小于等于 0。不可重试：需调用方修正参数。无需告警。</p>
     */
    ORDER_AMOUNT_INVALID("ORDER_AMOUNT_INVALID", "order amount must be greater than 0"),

    /**
     * 订单不存在（HTTP 404）。
     *
     * <p>产生原因：订单号 / 主键不存在，或不在当前租户与数据权限范围内。不可重试。
     * 无需告警；短时间大量出现时排查调用方是否传错订单号。</p>
     */
    ORDER_NOT_FOUND("ORDER_NOT_FOUND", "order not found");

    private final String code;

    private final String message;

    OrderErrorCode(String code, String message) {
        this.code = code;
        this.message = message;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }
}
