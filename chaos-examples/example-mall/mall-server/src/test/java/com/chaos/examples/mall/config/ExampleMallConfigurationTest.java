package com.chaos.examples.mall.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import org.junit.jupiter.api.Test;

/**
 * {@link ExampleMallConfiguration} 服务级租户状态装配单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ExampleMallConfigurationTest {

    @Test
    void shouldResolveTenantStatus() {
        TenantStatusProvider tenantStatusProvider = new ExampleMallConfiguration().mallTenantStatusProvider();

        assertThat(tenantStatusProvider.get("tenant-a").status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(tenantStatusProvider.get("tenant-frozen").status()).isEqualTo(TenantStatus.FROZEN);
        assertThat(tenantStatusProvider.get("tenant-unknown").status()).isEqualTo(TenantStatus.UNKNOWN);
    }
}
