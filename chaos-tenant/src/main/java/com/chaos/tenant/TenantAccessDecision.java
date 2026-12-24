package com.chaos.tenant;

import java.util.Objects;

/**
 * 租户访问决策结果。
 *
 * @param allowed 是否允许访问
 * @param tenant 租户运行态描述
 * @param reason 拒绝原因
 * @author Michael
 * @since 1.0.0
 */
public record TenantAccessDecision(
        boolean allowed,
        TenantDescriptor tenant,
        String reason
) {

    /**
     * 租户 ID 格式非法时的拒绝原因；过滤器据此返回 400。
     *
     * @since 4.4.0
     */
    public static final String REASON_MALFORMED = "tenant id is malformed";

    /**
     * 租户状态来源不可用时的拒绝原因；过滤器据此返回 503。
     *
     * @since 4.4.0
     */
    public static final String REASON_UNAVAILABLE = "tenant status is unavailable";

    /**
     * 规范化决策结果。
     */
    public TenantAccessDecision {
        tenant = tenant == null ? TenantDescriptor.unknown("") : tenant;
        reason = Objects.requireNonNullElse(reason, "");
    }

    /**
     * 创建允许访问的决策。
     */
    public static TenantAccessDecision allow(TenantDescriptor tenant) {
        return new TenantAccessDecision(true, tenant, "");
    }

    /**
     * 是否因为租户 ID 格式非法被拒绝（应返回 400，而不是 403）。
     *
     * @return 格式非法时返回 {@code true}
     * @since 4.4.0
     */
    public boolean malformed() {
        return !allowed && REASON_MALFORMED.equals(reason);
    }

    /**
     * 是否因为租户状态来源不可用被拒绝（应返回 503，而不是 403）。
     *
     * @return 状态来源不可用时返回 {@code true}
     * @since 4.4.0
     */
    public boolean unavailable() {
        return !allowed && REASON_UNAVAILABLE.equals(reason);
    }

    /**
     * 创建拒绝访问的决策。
     */
    public static TenantAccessDecision deny(TenantDescriptor tenant, String reason) {
        return new TenantAccessDecision(false, tenant, reason);
    }
}
