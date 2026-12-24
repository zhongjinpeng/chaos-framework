package com.chaos.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 租户访问校验器测试。
 */
class TenantAccessValidatorTest {

    /**
     * fail-closed 开启时，缺失租户 ID 应拒绝访问。
     */
    @Test
    void shouldDenyMissingTenantWhenFailClosed() {
        TenantAccessValidator validator = new TenantAccessValidator(new NoopTenantStatusProvider(), true);

        TenantAccessDecision decision = validator.validate("");

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.reason()).contains("missing");
    }

    /**
     * 租户状态正常时应允许访问。
     */
    @Test
    void shouldAllowActiveTenant() {
        TenantAccessValidator validator = new TenantAccessValidator(new NoopTenantStatusProvider(), true);

        TenantAccessDecision decision = validator.validate("tenant-a");

        assertThat(decision.allowed()).isTrue();
        assertThat(decision.tenant().status()).isEqualTo(TenantStatus.ACTIVE);
    }

    /**
     * 冻结租户在 fail-closed 模式下应拒绝访问。
     */
    @Test
    void shouldDenyFrozenTenantWhenFailClosed() {
        TenantStatusProvider provider = tenantId -> new TenantDescriptor(
                tenantId,
                TenantStatus.FROZEN,
                TenantPlan.empty(),
                TenantIsolationMode.SHARED_SCHEMA
        );
        TenantAccessValidator validator = new TenantAccessValidator(provider, true);

        TenantAccessDecision decision = validator.validate("tenant-a");

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.reason()).contains(TenantStatus.FROZEN.name());
    }

    /**
     * 畸形租户 ID 不抛异常，且无论 fail-closed 与否都拒绝；过滤器据此返回 400。
     */
    @Test
    void shouldDenyMalformedTenantIdWithoutThrowing() {
        TenantStatusProvider provider = tenantId -> {
            throw new AssertionError("malformed tenant id must not reach the status provider");
        };

        for (boolean failClosed : new boolean[] {true, false}) {
            TenantAccessDecision decision =
                    new TenantAccessValidator(provider, failClosed).validate("bad id\n' or 1=1");

            assertThat(decision.allowed()).isFalse();
            assertThat(decision.malformed()).isTrue();
            assertThat(decision.unavailable()).isFalse();
            assertThat(decision.tenant().tenantId()).isEmpty();
        }
    }

    /**
     * 状态来源故障：fail-closed 下是“不可用”（503），不是普通拒绝（403）；fail-open 下放行。
     */
    @Test
    void shouldReportUnavailableWhenStatusSourceFails() {
        TenantStatusProvider provider = tenantId -> {
            throw new TenantStatusUnavailableException("redis down", new IllegalStateException("down"));
        };

        TenantAccessDecision closed = new TenantAccessValidator(provider, true).validate("tenant-a");
        TenantAccessDecision open = new TenantAccessValidator(provider, false).validate("tenant-a");

        assertThat(closed.allowed()).isFalse();
        assertThat(closed.unavailable()).isTrue();
        assertThat(closed.malformed()).isFalse();
        assertThat(open.allowed()).isTrue();
        assertThat(open.unavailable()).isFalse();
    }
}
