package com.chaos.autoconfigure.support;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.core.env.Environment;

/**
 * 解析“超级管理员角色对哪些租户生效”。
 *
 * <p>资源服务器（{@code chaos.security.access.admin-tenant-ids}）与网关（{@code chaos.gateway.access.admin-tenant-ids}）
 * 使用同一条规则：显式配置优先；没有配置时取 {@code chaos.tenant.platform-tenant-id}；两者都为空则不限制租户。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class AdminTenants {

    private static final String PLATFORM_TENANT_PROPERTY = "chaos.tenant.platform-tenant-id";

    private AdminTenants() {
    }

    /**
     * 解析允许使用超级管理员角色的租户。
     *
     * @param configured 显式配置的租户 ID
     * @param environment Spring 环境
     * @return 租户 ID 集合；为空表示不限制
     */
    public static Set<String> resolve(Collection<String> configured, Environment environment) {
        Set<String> result = new LinkedHashSet<>();
        if (configured != null) {
            for (String tenantId : configured) {
                if (tenantId != null && !tenantId.isBlank()) {
                    result.add(tenantId.trim());
                }
            }
        }
        if (result.isEmpty() && environment != null) {
            String platformTenantId = environment.getProperty(PLATFORM_TENANT_PROPERTY, "");
            if (!platformTenantId.isBlank()) {
                result.add(platformTenantId.trim());
            }
        }
        return result;
    }
}
