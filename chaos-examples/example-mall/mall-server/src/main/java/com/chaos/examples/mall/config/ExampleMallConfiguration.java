package com.chaos.examples.mall.config;

import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import java.util.List;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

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
     * <p>租户目录来自配置 {@code example.tenants.active} / {@code example.tenants.frozen}（生产经环境变量
     * {@code EXAMPLE_TENANTS_ACTIVE} 等注入），未配置时使用本地演示租户。真实业务应对接租户中心。</p>
     *
     * @param environment 环境配置
     * @return 租户状态提供者
     */
    @Bean
    @ConditionalOnMissingBean(TenantStatusProvider.class)
    public TenantStatusProvider mallTenantStatusProvider(Environment environment) {
        Binder binder = Binder.get(environment);
        Set<String> active = Set.copyOf(binder.bind("example.tenants.active", Bindable.listOf(String.class))
                .orElse(List.of("tenant-a", "tenant-b")));
        Set<String> frozen = Set.copyOf(binder.bind("example.tenants.frozen", Bindable.listOf(String.class))
                .orElse(List.of("tenant-frozen")));
        return tenantId -> {
            if (active.contains(tenantId)) {
                return new TenantDescriptor(tenantId, TenantStatus.ACTIVE, TenantPlan.empty(),
                        TenantIsolationMode.SHARED_SCHEMA);
            }
            if (frozen.contains(tenantId)) {
                return new TenantDescriptor(tenantId, TenantStatus.FROZEN, TenantPlan.empty(),
                        TenantIsolationMode.SHARED_SCHEMA);
            }
            return TenantDescriptor.unknown(tenantId);
        };
    }
}
