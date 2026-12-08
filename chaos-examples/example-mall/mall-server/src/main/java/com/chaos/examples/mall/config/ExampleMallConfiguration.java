package com.chaos.examples.mall.config;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.http.client.RequestBearerTokenProvider;
import com.chaos.http.client.ServiceTokenProvider;
import com.chaos.http.client.feign.ServiceTokenFeignInterceptor;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import feign.RequestInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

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
     * 为跨服务写请求自动派生或生成 {@code Idempotency-Key} 请求头，满足下游 {@code order-service} 幂等契约。
     *
     * @return OpenFeign 幂等键注入拦截器
     */
    @Bean
    public RequestInterceptor mallIdempotencyFeignInterceptor() {
        return template -> {
            String method = template.method();
            if (method == null || "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)) {
                return;
            }
            if (template.headers().containsKey(ChaosHeaders.IDEMPOTENCY_KEY)) {
                return;
            }
            String key = null;
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes servletAttributes) {
                HttpServletRequest inbound = servletAttributes.getRequest();
                String inboundKey = inbound.getHeader(ChaosHeaders.IDEMPOTENCY_KEY);
                if (inboundKey != null && !inboundKey.isBlank()) {
                    key = "mall-" + inboundKey.trim();
                }
            }
            template.header(ChaosHeaders.IDEMPOTENCY_KEY, key != null ? key : "mall-" + UUID.randomUUID());
        };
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
