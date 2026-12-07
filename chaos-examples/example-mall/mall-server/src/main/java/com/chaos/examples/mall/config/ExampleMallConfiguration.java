package com.chaos.examples.mall.config;

import com.chaos.http.client.RequestBearerTokenProvider;
import com.chaos.http.client.ServiceTokenProvider;
import com.chaos.http.client.feign.ServiceTokenFeignInterceptor;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 商城服务跨服务调用令牌透传与租户治理装配配置。
 *
 * @author Michael
 * @since 1.0.0
 */
@Configuration(proxyBeanMethods = false)
public class ExampleMallConfiguration {

    /**
     * 注册跨服务调用入站 Bearer 令牌透传提供者，调用 {@code order-service} 时保留当前用户身份。
     *
     * @return 服务间令牌提供者
     */
    @Bean
    @ConditionalOnMissingBean(ServiceTokenProvider.class)
    public ServiceTokenProvider mallServiceTokenProvider() {
        return new RequestBearerTokenProvider();
    }

    /**
     * 将 {@link ServiceTokenProvider} 桥接至 OpenFeign 出站请求拦截器。
     *
     * @param serviceTokenProvider 服务间令牌提供者
     * @return OpenFeign 令牌透传拦截器
     */
    @Bean
    @ConditionalOnMissingBean(ServiceTokenFeignInterceptor.class)
    public ServiceTokenFeignInterceptor mallServiceTokenFeignInterceptor(ServiceTokenProvider serviceTokenProvider) {
        return new ServiceTokenFeignInterceptor(serviceTokenProvider);
    }

    /**
     * 注册商城示例租户状态提供者。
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
