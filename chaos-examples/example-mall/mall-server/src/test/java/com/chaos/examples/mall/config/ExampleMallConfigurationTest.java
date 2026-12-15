package com.chaos.examples.mall.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * {@link ExampleMallConfiguration} 服务级租户状态装配单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ExampleMallConfigurationTest {

    @Test
    void shouldResolveTenantStatus() {
        TenantStatusProvider tenantStatusProvider =
                new ExampleMallConfiguration().mallTenantStatusProvider(new MockEnvironment());

        assertThat(tenantStatusProvider.get("tenant-a").status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(tenantStatusProvider.get("tenant-frozen").status()).isEqualTo(TenantStatus.FROZEN);
        assertThat(tenantStatusProvider.get("tenant-unknown").status()).isEqualTo(TenantStatus.UNKNOWN);
    }

    @Test
    void shouldReadTenantDirectoryFromConfiguration() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("example.tenants.active", "tenant-x")
                .withProperty("example.tenants.frozen", "tenant-a");
        TenantStatusProvider tenantStatusProvider = new ExampleMallConfiguration().mallTenantStatusProvider(environment);

        assertThat(tenantStatusProvider.get("tenant-x").status()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(tenantStatusProvider.get("tenant-a").status()).isEqualTo(TenantStatus.FROZEN);
        assertThat(tenantStatusProvider.get("tenant-b").status()).isEqualTo(TenantStatus.UNKNOWN);
    }
}
