package com.chaos.tenant;

import com.chaos.core.context.ContextIdentifiers;

/**
 * 租户访问校验器。
 *
 * <p>三类拒绝要区分：租户 ID 格式非法（{@link TenantAccessDecision#malformed()}，400）、
 * 状态来源不可用（{@link TenantAccessDecision#unavailable()}，503）、租户不可访问（403）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TenantAccessValidator {

    private final TenantStatusProvider tenantStatusProvider;

    private final boolean defaultFailClosed;

    /**
     * 创建租户访问校验器。
     */
    public TenantAccessValidator(TenantStatusProvider tenantStatusProvider, boolean failClosed) {
        this.tenantStatusProvider = tenantStatusProvider;
        this.defaultFailClosed = failClosed;
    }

    /**
     * 校验租户是否允许访问。
     */
    public TenantAccessDecision validate(String tenantId) {
        return validate(tenantId, defaultFailClosed);
    }

    /**
     * 使用调用方指定的 fail-closed 策略校验租户是否允许访问。
     */
    public TenantAccessDecision validate(String tenantId, boolean failClosed) {
        if (tenantId == null || tenantId.isBlank()) {
            TenantDescriptor unknown = TenantDescriptor.unknown("");
            return failClosed ? TenantAccessDecision.deny(unknown, "tenant id is missing")
                    : TenantAccessDecision.allow(unknown);
        }
        if (!ContextIdentifiers.isValidIdentifier(tenantId.trim())) {
            // 畸形租户 ID 不是“状态未知”：无论 fail-closed 与否都拒绝，且不把非法值带进描述对象（构造会抛异常）。
            return TenantAccessDecision.deny(TenantDescriptor.unknown(""), TenantAccessDecision.REASON_MALFORMED);
        }
        TenantDescriptor descriptor;
        try {
            descriptor = tenantStatusProvider.get(tenantId);
        } catch (TenantStatusUnavailableException ex) {
            TenantDescriptor unknown = TenantDescriptor.unknown(tenantId);
            return failClosed ? TenantAccessDecision.deny(unknown, TenantAccessDecision.REASON_UNAVAILABLE)
                    : TenantAccessDecision.allow(unknown);
        }
        if (descriptor == null) {
            descriptor = TenantDescriptor.unknown(tenantId);
        }
        if (descriptor.accessible()) {
            return TenantAccessDecision.allow(descriptor);
        }
        return failClosed ? TenantAccessDecision.deny(descriptor, "tenant status is " + descriptor.status().name())
                : TenantAccessDecision.allow(descriptor);
    }
}
