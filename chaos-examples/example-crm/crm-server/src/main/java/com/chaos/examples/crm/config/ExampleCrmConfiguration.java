package com.chaos.examples.crm.config;

import com.chaos.http.client.RequestBearerTokenProvider;
import com.chaos.http.client.ServiceTokenProvider;
import com.chaos.http.client.feign.ServiceTokenFeignInterceptor;
import com.chaos.service.event.DomainEventPublisher;
import com.chaos.service.event.TransactionalDomainEventPublisher;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * CRM 服务装配配置类。
 *
 * @author Michael
 * @since 1.0.0
 */
@Configuration(proxyBeanMethods = false)
public class ExampleCrmConfiguration {

    /**
     * 兜底装配事务安全领域事件发布器，供 {@code crm-customer} 发布客户注册事件。
     *
     * @param applicationEventPublisher Spring 事件发布器
     * @return 领域事件发布器
     */
    @Bean
    @ConditionalOnMissingBean(DomainEventPublisher.class)
    public DomainEventPublisher crmDomainEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        return new TransactionalDomainEventPublisher(applicationEventPublisher);
    }

    /**
     * 注册跨服务调用入站 Bearer 令牌透传提供者，使 {@code crm-ticket} 经 OpenFeign 调用
     * {@code order-service} 核验订单时保留当前用户身份。
     *
     * @return 请求级 Bearer 令牌提供者
     */
    @Bean
    @ConditionalOnMissingBean(ServiceTokenProvider.class)
    public RequestBearerTokenProvider crmRequestBearerTokenProvider() {
        return new RequestBearerTokenProvider();
    }

    /**
     * 将 {@link ServiceTokenProvider} 桥接至 OpenFeign 出站请求头拦截器。
     *
     * @param serviceTokenProvider 服务间令牌提供者
     * @return OpenFeign 令牌透传拦截器
     */
    @Bean
    @ConditionalOnMissingBean(ServiceTokenFeignInterceptor.class)
    public ServiceTokenFeignInterceptor crmServiceTokenFeignInterceptor(ServiceTokenProvider serviceTokenProvider) {
        return new ServiceTokenFeignInterceptor(serviceTokenProvider);
    }

    /**
     * 注册 CRM 示例租户状态提供者。
     *
     * @return 租户状态提供者
     */
    @Bean
    @ConditionalOnMissingBean(TenantStatusProvider.class)
    public TenantStatusProvider crmTenantStatusProvider() {
        return tenantId -> switch (tenantId) {
            case "tenant-a", "tenant-b", "tenant-crm" -> new TenantDescriptor(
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
