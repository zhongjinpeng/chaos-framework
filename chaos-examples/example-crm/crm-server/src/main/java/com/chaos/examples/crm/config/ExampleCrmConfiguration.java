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
import java.util.List;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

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
     * <p>租户目录来自配置 {@code example.tenants.active} / {@code example.tenants.frozen}（生产经环境变量
     * {@code EXAMPLE_TENANTS_ACTIVE} 等注入），未配置时使用本地演示租户。真实业务应对接租户中心。</p>
     *
     * @param environment 环境配置
     * @return 租户状态提供者
     */
    @Bean
    @ConditionalOnMissingBean(TenantStatusProvider.class)
    public TenantStatusProvider crmTenantStatusProvider(Environment environment) {
        Binder binder = Binder.get(environment);
        Set<String> active = Set.copyOf(binder.bind("example.tenants.active", Bindable.listOf(String.class))
                .orElse(List.of("tenant-a", "tenant-b", "tenant-crm")));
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
