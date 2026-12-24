package com.chaos.tenant.access;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantStatusProvider;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 应用没有提供 {@link TenantAccessAuthorizer} 时的默认判定器。
 *
 * <p>{@code feature:} 前缀的策略按 {@link TenantStatusProvider} 返回的套餐配额判定：租户可访问且配额大于 0 才允许。
 * 其他策略名的含义只有应用知道，一律拒绝并对每个策略名告警一次，避免接口标注了 {@link RequireTenantAccess}
 * 却因缺少判定器而被静默放行。租户状态来源不可用时 {@code TenantStatusUnavailableException} 原样抛出，
 * 由统一异常处理返回 503，而不是把故障当成“没有开通该功能”。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class PlanTenantAccessAuthorizer implements TenantAccessAuthorizer {

    private static final Logger LOG = LoggerFactory.getLogger(PlanTenantAccessAuthorizer.class);

    private final TenantStatusProvider tenantStatusProvider;

    private final Set<String> warnedPolicies = ConcurrentHashMap.newKeySet();

    /**
     * 创建默认判定器。
     *
     * @param tenantStatusProvider 租户状态与套餐来源
     */
    public PlanTenantAccessAuthorizer(TenantStatusProvider tenantStatusProvider) {
        this.tenantStatusProvider = Objects.requireNonNull(
                tenantStatusProvider, "tenantStatusProvider must not be null");
    }

    @Override
    public boolean isAllowed(String policy, String tenantId) {
        if (policy == null || !policy.startsWith(TenantAccessRequirement.FEATURE_POLICY_PREFIX)) {
            if (warnedPolicies.add(String.valueOf(policy))) {
                LOG.warn("Tenant access policy \"{}\" is denied because no TenantAccessAuthorizer bean is defined; "
                                + "register one to interpret application-defined policies", policy);
            }
            return false;
        }
        if (tenantId == null || tenantId.isBlank()) {
            return false;
        }
        TenantDescriptor descriptor = tenantStatusProvider.get(tenantId);
        if (descriptor == null || !descriptor.accessible() || descriptor.plan() == null) {
            return false;
        }
        Long quota = descriptor.plan().quotas()
                .get(policy.substring(TenantAccessRequirement.FEATURE_POLICY_PREFIX.length()));
        return quota != null && quota > 0L;
    }
}
