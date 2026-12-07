package com.chaos.examples.crm.api.error;

import com.chaos.core.exception.ErrorCode;

/**
 * CRM 服务对外稳定业务错误码。
 *
 * <p>命名遵循 {@code {服务前缀}_{语义}}，HTTP 状态由语义后缀决定（见 {@code ErrorCodeConventions}）。
 * 错误码一旦发布即为对外契约，只能新增，不得改名或改变含义。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public enum CrmErrorCode implements ErrorCode {

    /**
     * 客户不存在（HTTP 404）。
     *
     * <p>产生原因：客户 ID 不存在或不属于当前租户。不可重试。无需告警。</p>
     */
    CUSTOMER_NOT_FOUND("CRM_CUSTOMER_NOT_FOUND", "客户档案不存在"),

    /**
     * 客户状态冲突：账户已冻结，禁止办理售后与积分业务（HTTP 409）。
     *
     * <p>产生原因：客户被冻结后仍发起业务。不可直接重试：需先解冻客户。无需告警。</p>
     */
    CUSTOMER_FROZEN("CRM_CUSTOMER_STATE_CONFLICT", "客户账户已冻结，无法办理售后或积分业务");

    private final String code;

    private final String message;

    CrmErrorCode(String code, String message) {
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
