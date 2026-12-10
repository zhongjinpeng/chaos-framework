package com.chaos.examples.mall.config;

import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 商城服务级装配配置。
 *
 * <p>只保留横跨 inventory、promotion、checkout 全部业务包的服务级治理装配（租户状态）。
 * 归属单个业务包的装配放在该业务包的 {@code infrastructure.config} 下，
 * 例如结算出站调用见 {@code checkout.infrastructure.config.CheckoutRemoteClientConfiguration}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Configuration(proxyBeanMethods = false)
public class ExampleMallConfiguration {

    /**
     * 注册商城示例租户状态提供者，对服务内所有业务包的入站请求生效。
     *
     * @return 租户状态提供者
     */
    @Bean
    @ConditionalOnMissingBean(TenantStatusProvider.class)
    public TenantStatusProvider mallTenantStatusProvider() {
        return tenantId -> switch (tenantId) {
            case "tenant-a", "tenant-b" -> new TenantDescriptor(
                    tenantId,
                    TenantStatus.ACTIVE,
                    TenantPlan.empty(),
                    TenantIsolationMode.SHARED_SCHEMA);
            case "tenant-frozen" -> new TenantDescriptor(
                    tenantId,
                    TenantStatus.FROZEN,
                    TenantPlan.empty(),
                    TenantIsolationMode.SHARED_SCHEMA);
            default -> TenantDescriptor.unknown(tenantId);
        };
    }
}
