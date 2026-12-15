package com.chaos.tenant.access;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link PlanTenantAccessAuthorizer} 单元测试。
 */
class PlanTenantAccessAuthorizerTest {

    private final PlanTenantAccessAuthorizer authorizer = new PlanTenantAccessAuthorizer(id -> switch (id) {
        case "pro" -> tenant(id, TenantStatus.ACTIVE, 1L);
        case "exhausted" -> tenant(id, TenantStatus.ACTIVE, 0L);
        case "frozen" -> tenant(id, TenantStatus.FROZEN, 1L);
        default -> null;
    });

    @Test
    void shouldAllowFeatureOnlyForAccessibleTenantWithPositiveQuota() {
        assertThat(authorizer.isAllowed("feature:ai", "pro")).isTrue();
        assertThat(authorizer.isAllowed("feature:other", "pro")).isFalse();
        assertThat(authorizer.isAllowed("feature:ai", "exhausted")).isFalse();
        assertThat(authorizer.isAllowed("feature:ai", "frozen")).isFalse();
        assertThat(authorizer.isAllowed("feature:ai", "unknown")).isFalse();
        assertThat(authorizer.isAllowed("feature:ai", null)).isFalse();
    }

    @Test
    void shouldDenyApplicationDefinedPolicies() {
        assertThat(authorizer.isAllowed("ENTERPRISE_ONLY", "pro")).isFalse();
        assertThat(authorizer.isAllowed(null, "pro")).isFalse();
    }

    private static TenantDescriptor tenant(String id, TenantStatus status, long quota) {
        return new TenantDescriptor(id, status, new TenantPlan("p", "P", null, Map.of("ai", quota)), null);
    }
}
