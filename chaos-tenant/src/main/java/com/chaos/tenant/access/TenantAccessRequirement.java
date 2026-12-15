package com.chaos.tenant.access;

import com.chaos.tenant.TenantDescriptor;
import java.util.Optional;

/**
 * 从 {@link RequireTenantAccess} 解析出的接口准入要求，供 Servlet 与 WebFlux 执行器共用同一套判定规则。
 *
 * @param policy 应用自定义策略名，未声明时为空字符串
 * @param feature 套餐特性 / 配额键，未声明时为空字符串
 * @author Michael
 * @since 1.0.0
 */
public record TenantAccessRequirement(String policy, String feature) {

    /**
     * 委托 {@link TenantAccessAuthorizer} 判定套餐特性时使用的策略名前缀。
     */
    public static final String FEATURE_POLICY_PREFIX = "feature:";

    /**
     * 规范化字段，并拒绝两者都为空的声明。
     */
    public TenantAccessRequirement {
        policy = policy == null ? "" : policy.trim();
        feature = feature == null ? "" : feature.trim();
        if (policy.isEmpty() && feature.isEmpty()) {
            throw new IllegalStateException("@RequireTenantAccess requires non-blank value or feature");
        }
    }

    /**
     * 由注解声明创建准入要求。
     *
     * @param access 控制器方法或类型上的声明
     * @return 准入要求
     */
    public static TenantAccessRequirement of(RequireTenantAccess access) {
        return new TenantAccessRequirement(access.value(), access.feature());
    }

    /**
     * 判定租户是否满足要求。
     *
     * @param authorizer 策略判定器
     * @param tenantId 可信上下文中的租户 ID，可为空
     * @param descriptor 已校验的租户描述，可为 {@code null}
     * @return 拒绝原因；允许访问时为空
     */
    public Optional<Denial> evaluate(
            TenantAccessAuthorizer authorizer, String tenantId, TenantDescriptor descriptor) {
        if (!policy.isEmpty() && !authorizer.isAllowed(policy, tenantId)) {
            return Optional.of(new Denial(policy, "policy"));
        }
        if (!feature.isEmpty() && !featureAllowed(authorizer, tenantId, descriptor)) {
            return Optional.of(new Denial(FEATURE_POLICY_PREFIX + feature, "feature"));
        }
        return Optional.empty();
    }

    private boolean featureAllowed(
            TenantAccessAuthorizer authorizer, String tenantId, TenantDescriptor descriptor) {
        if (tenantId == null || tenantId.isBlank()) {
            return false;
        }
        Long quota = descriptor == null || descriptor.plan() == null
                ? null
                : descriptor.plan().quotas().get(feature);
        return quota != null ? quota > 0L : authorizer.isAllowed(FEATURE_POLICY_PREFIX + feature, tenantId);
    }

    /**
     * 拒绝结果。
     *
     * @param policyKey 未满足的策略键
     * @param reason 指标使用的低基数原因：{@code policy} 或 {@code feature}
     */
    public record Denial(String policyKey, String reason) {
    }
}
