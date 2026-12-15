package com.chaos.tenant;

import com.chaos.core.context.ContextIdentifiers;
import java.time.Instant;
import java.util.Objects;

/**
 * 租户运行态描述。
 *
 * @param tenantId 租户 ID
 * @param status 租户状态
 * @param plan 套餐信息
 * @param isolationMode 数据隔离模式
 * @author Michael
 * @since 1.0.0
 */
public record TenantDescriptor(
        String tenantId,
        TenantStatus status,
        TenantPlan plan,
        TenantIsolationMode isolationMode
) {

    /**
     * 规范化并校验租户描述字段，拒绝控制字符与非法标识符以防跨层注入。
     */
    public TenantDescriptor {
        tenantId = Objects.requireNonNullElse(tenantId, "").trim();
        if (!tenantId.isEmpty() && !ContextIdentifiers.isValidIdentifier(tenantId)) {
            throw new IllegalArgumentException("Invalid tenantId format: " + tenantId);
        }
        status = Objects.requireNonNullElse(status, TenantStatus.UNKNOWN);
        plan = plan == null ? TenantPlan.empty() : plan;
        isolationMode = Objects.requireNonNullElse(isolationMode, TenantIsolationMode.SHARED_SCHEMA);
    }

    /**
     * 创建未知租户描述。
     */
    public static TenantDescriptor unknown(String tenantId) {
        return new TenantDescriptor(tenantId, TenantStatus.UNKNOWN, TenantPlan.empty(), TenantIsolationMode.SHARED_SCHEMA);
    }

    /**
     * 创建正常租户描述。
     */
    public static TenantDescriptor active(String tenantId) {
        return new TenantDescriptor(tenantId, TenantStatus.ACTIVE, TenantPlan.empty(), TenantIsolationMode.SHARED_SCHEMA);
    }

    /**
     * 当前租户是否允许访问业务资源（状态有效且套餐未过期）。
     */
    public boolean accessible() {
        return status.isAccessible() && !plan.isExpired(Instant.now());
    }
}
