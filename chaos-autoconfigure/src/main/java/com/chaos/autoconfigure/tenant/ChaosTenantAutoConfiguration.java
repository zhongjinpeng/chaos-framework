package com.chaos.autoconfigure.tenant;

import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.exception.ErrorCode;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.tenant.NoopTenantStatusProvider;
import com.chaos.tenant.PlatformTenantContext;
import com.chaos.tenant.TenantAccessValidator;
import com.chaos.tenant.TenantStatusProvider;
import com.chaos.tenant.access.ConfigurableTenantAccessAuthorizer;
import com.chaos.tenant.access.PlanTenantAccessAuthorizer;
import com.chaos.tenant.access.TenantAccessAuthorizer;
import com.chaos.tenant.access.TenantAccessDeniedHandler;
import com.chaos.tenant.reactive.ReactiveTenantAccessWebFilter;
import com.chaos.tenant.reactive.ReactiveTenantPolicyWebFilter;
import com.chaos.tenant.redis.RedisTenantStatusProvider;
import com.chaos.tenant.servlet.TenantAccessServletFilter;
import com.chaos.tenant.servlet.TenantPolicyAccessInterceptor;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 租户治理自动装配。
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(afterName = "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration")
@ConditionalOnClass(TenantStatusProvider.class)
@ConditionalOnProperty(prefix = "chaos.tenant", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ChaosTenantProperties.class)
public class ChaosTenantAutoConfiguration {

    /**
     * Spring Security 过滤器链默认顺序为 -100，租户校验必须在认证之后执行才能拿到租户 ID。
     */
    private static final int TENANT_FILTER_ORDER = -90;

    /**
     * 平台租户上下文与可配置策略解释器装配（配置非空 {@code chaos.tenant.platform-tenant-id} 时生效；
     * 嵌套配置先于外层默认 {@link PlanTenantAccessAuthorizer} 处理）。
     */
    @Configuration(proxyBeanMethods = false)
    @Conditional(PlatformTenantConfiguredCondition.class)
    static class PlatformTenantConfiguration {

        /**
         * 存在 {@code chaos-security-api} 时优先通过 {@code LoginUserProvider} 读取已认证租户，
         * 与 {@code LoginUserUtils#requiredTenantId()} 保持一致（未登录抛 401、租户为空抛 403）；
         * 容器无 {@code LoginUserProvider} Bean 时回退读取 {@link RequestContext#tenantId()}。
         */
        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(name = "com.chaos.security.api.auth.LoginUserProvider")
        static class SecurityPlatformTenantContextConfiguration {

            @Bean
            @ConditionalOnMissingBean(PlatformTenantContext.class)
            PlatformTenantContext securityPlatformTenantContext(
                    ChaosTenantProperties properties,
                    ObjectProvider<com.chaos.security.api.auth.LoginUserProvider> loginUserProvider) {
                return new PlatformTenantContext(properties.getPlatformTenantId(), () -> {
                    com.chaos.security.api.auth.LoginUserProvider provider = loginUserProvider.getIfAvailable();
                    if (provider != null) {
                        var user = provider.currentUser()
                                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHORIZED));
                        String tenantId = user.tenantId();
                        if (tenantId == null || tenantId.isBlank()) {
                            throw new BizException(CommonErrorCode.FORBIDDEN);
                        }
                        return tenantId;
                    }
                    return requiredRequestContextTenant();
                });
            }
        }

        @Bean
        @ConditionalOnMissingBean(PlatformTenantContext.class)
        PlatformTenantContext platformTenantContext(ChaosTenantProperties properties) {
            return new PlatformTenantContext(
                    properties.getPlatformTenantId(),
                    ChaosTenantAutoConfiguration::requiredRequestContextTenant);
        }

        @Bean
        @ConditionalOnMissingBean(TenantAccessAuthorizer.class)
        TenantAccessAuthorizer configurableTenantAccessAuthorizer(
                PlatformTenantContext platformTenantContext,
                ChaosTenantProperties properties) {
            return new ConfigurableTenantAccessAuthorizer(
                    platformTenantContext::isPlatformTenant,
                    properties.getPolicy().effectiveMappings());
        }
    }

    /**
     * 从 Redis 读取租户状态（{@code chaos.tenant.redis-status.enabled=true} 时生效，嵌套配置先于外层默认提供者处理）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnProperty(prefix = "chaos.tenant.redis-status", name = "enabled", havingValue = "true")
    static class RedisTenantStatusConfiguration {

        @Bean
        @ConditionalOnMissingBean(TenantStatusProvider.class)
        RedisTenantStatusProvider redisTenantStatusProvider(
                StringRedisTemplate redisTemplate, ChaosTenantProperties properties) {
            ChaosTenantProperties.RedisStatus settings = properties.getRedisStatus();
            return new RedisTenantStatusProvider(redisTemplate, settings.getKeyPrefix(), settings.getCacheTtl(),
                    settings.getCacheMaxSize(), settings.getStaleIfErrorTtl());
        }

        /**
         * 订阅租户状态失效通知：租户中心写入新状态后发布租户 ID，各实例立即清掉本地缓存。
         *
         * <p>使用独立的监听容器，不占用业务自己的 {@code RedisMessageListenerContainer}。</p>
         */
        @Bean(name = "chaosTenantStatusInvalidationListenerContainer")
        @ConditionalOnBean({RedisTenantStatusProvider.class, RedisConnectionFactory.class})
        @ConditionalOnMissingBean(name = "chaosTenantStatusInvalidationListenerContainer")
        @ConditionalOnProperty(prefix = "chaos.tenant.redis-status", name = "invalidation-enabled",
                havingValue = "true", matchIfMissing = true)
        RedisMessageListenerContainer chaosTenantStatusInvalidationListenerContainer(
                RedisConnectionFactory connectionFactory,
                RedisTenantStatusProvider provider,
                ChaosTenantProperties properties) {
            RedisMessageListenerContainer container = new RedisMessageListenerContainer();
            container.setConnectionFactory(connectionFactory);
            container.addMessageListener(provider,
                    new ChannelTopic(properties.getRedisStatus().getInvalidationChannel()));
            return container;
        }
    }

    /**
     * 注册默认租户状态提供者。
     */
    @Bean
    @ConditionalOnMissingBean
    public TenantStatusProvider tenantStatusProvider() {
        return new NoopTenantStatusProvider();
    }

    /**
     * 生产环境禁止使用默认租户状态提供者（默认阻断启动）。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosTenantProductionSafetyChecker")
    public SmartInitializingSingleton chaosTenantProductionSafetyChecker(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory) {
        return () -> ProductionSafety.checkUnsafeDefaultBeans(
                environment,
                beanFactory,
                Map.of(
                        NoopTenantStatusProvider.class.getName(),
                        "chaos-tenant: 生产环境不能使用 NoopTenantStatusProvider，请接入真实租户中心或租户仓储"
                )
        );
    }

    /**
     * 注册默认租户访问校验器。
     */
    @Bean
    @ConditionalOnMissingBean
    public TenantAccessValidator tenantAccessValidator(
            TenantStatusProvider tenantStatusProvider,
            ChaosTenantProperties properties) {
        return new TenantAccessValidator(tenantStatusProvider, properties.isFailClosed());
    }

    /**
     * 应用没有提供判定器时，套餐特性按租户配额判定，自定义策略名一律拒绝，避免 {@code @RequireTenantAccess} 静默失效。
     */
    @Bean
    @ConditionalOnMissingBean
    public TenantAccessAuthorizer tenantAccessAuthorizer(TenantStatusProvider tenantStatusProvider) {
        return new PlanTenantAccessAuthorizer(tenantStatusProvider);
    }

    /**
     * Servlet 服务租户状态校验。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "jakarta.servlet.Filter")
    @ConditionalOnProperty(prefix = "chaos.tenant.filter", name = "enabled", havingValue = "true")
    static class TenantServletFilterConfiguration {

        /**
         * 注册租户状态校验过滤器。
         */
        @Bean
        @ConditionalOnMissingBean(name = "tenantAccessServletFilter")
        FilterRegistrationBean<TenantAccessServletFilter> tenantAccessServletFilter(
                TenantAccessValidator validator,
                ChaosTenantProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            FilterRegistrationBean<TenantAccessServletFilter> registration = new FilterRegistrationBean<>(
                    new TenantAccessServletFilter(validator, properties.getFilter().getExcludePaths(),
                            metricsProvider.getIfAvailable()));
            registration.setOrder(TENANT_FILTER_ORDER);
            return registration;
        }
    }

    /**
     * WebFlux 响应式服务租户状态校验（排除网关 {@code GlobalFilter}，避免与网关入口过滤器重复执行）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
    @ConditionalOnClass(name = {
            "org.springframework.web.server.WebFilter",
            "com.chaos.tenant.reactive.ReactiveTenantAccessWebFilter"
    })
    @ConditionalOnMissingClass("org.springframework.cloud.gateway.filter.GlobalFilter")
    @ConditionalOnProperty(prefix = "chaos.tenant.filter", name = "enabled", havingValue = "true")
    static class TenantReactiveFilterConfiguration {

        /**
         * 注册响应式租户状态校验过滤器。
         */
        @Bean
        @ConditionalOnMissingBean(ReactiveTenantAccessWebFilter.class)
        ReactiveTenantAccessWebFilter reactiveTenantAccessWebFilter(
                TenantAccessValidator validator,
                ChaosTenantProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            return new ReactiveTenantAccessWebFilter(
                    validator,
                    properties.getFilter().getExcludePaths(),
                    metricsProvider.getIfAvailable());
        }
    }

    /**
     * 基于 {@code @RequireTenantAccess} 的租户访问策略 WebFlux 过滤器自动装配（网关没有业务控制器，不装配）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
    @ConditionalOnClass(name = {
            "org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping",
            "com.chaos.tenant.reactive.ReactiveTenantPolicyWebFilter"
    })
    @ConditionalOnMissingClass("org.springframework.cloud.gateway.filter.GlobalFilter")
    static class TenantPolicyReactiveConfiguration {

        @Bean
        @ConditionalOnMissingBean(ReactiveTenantPolicyWebFilter.class)
        ReactiveTenantPolicyWebFilter reactiveTenantPolicyWebFilter(
                ObjectProvider<RequestMappingHandlerMapping> handlerMappings,
                TenantAccessAuthorizer authorizer,
                ChaosTenantProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            return new ReactiveTenantPolicyWebFilter(
                    () -> handlerMappings.orderedStream().toList(),
                    authorizer,
                    properties.getPolicy().effectiveEnforce(properties.isFailClosed()),
                    metricsProvider.getIfAvailable());
        }
    }

    /**
     * 基于 {@code @RequireTenantAccess} 的租户访问策略 MVC 拦截器自动装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = {
            "org.springframework.web.servlet.config.annotation.WebMvcConfigurer",
            "com.chaos.tenant.servlet.TenantPolicyAccessInterceptor"
    })
    static class TenantPolicyMvcConfiguration {

        @Bean
        @ConditionalOnMissingBean(TenantAccessDeniedHandler.class)
        TenantAccessDeniedHandler chaosTenantAccessDeniedHandler(ChaosTenantProperties properties) {
            ChaosTenantProperties.Policy policyConfig = properties.getPolicy();
            String deniedCode = policyConfig.getDeniedErrorCode();
            String deniedMessage = policyConfig.getDeniedMessage();
            if (deniedCode != null && !deniedCode.isBlank()) {
                return (policy, tenantId) -> {
                    String effectiveMessage = deniedMessage != null && !deniedMessage.isBlank()
                            ? deniedMessage
                            : "Tenant policy '" + policy + "' denied access for tenant '" + tenantId + "'";
                    return new BizException(new ConfiguredTenantDeniedErrorCode(deniedCode, effectiveMessage));
                };
            }
            return (policy, tenantId) -> new BizException(
                    CommonErrorCode.FORBIDDEN,
                    "Tenant policy '" + policy + "' denied access for tenant '" + tenantId + "'");
        }

        @Bean
        @ConditionalOnMissingBean(name = "chaosTenantPolicyWebMvcConfigurer")
        WebMvcConfigurer chaosTenantPolicyWebMvcConfigurer(
                TenantAccessAuthorizer authorizer,
                TenantAccessDeniedHandler deniedHandler,
                ChaosTenantProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            TenantPolicyAccessInterceptor interceptor = new TenantPolicyAccessInterceptor(
                    authorizer,
                    deniedHandler,
                    properties.getPolicy().effectiveEnforce(properties.isFailClosed()),
                    metricsProvider.getIfAvailable());
            int order = properties.getPolicy().getInterceptorOrder();
            return new WebMvcConfigurer() {
                @Override
                public void addInterceptors(InterceptorRegistry registry) {
                    registry.addInterceptor(interceptor).order(order);
                }
            };
        }
    }

    private static String requiredRequestContextTenant() {
        String tenantId = RequestContext.tenantId();
        if (tenantId == null || tenantId.isBlank()) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        return tenantId;
    }

    private static final class PlatformTenantConfiguredCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String value = context.getEnvironment().getProperty("chaos.tenant.platform-tenant-id");
            if (value != null && !value.isBlank()) {
                return ConditionOutcome.match("chaos.tenant.platform-tenant-id is configured");
            }
            return ConditionOutcome.noMatch("chaos.tenant.platform-tenant-id is absent or blank");
        }
    }

    private record ConfiguredTenantDeniedErrorCode(String code, String message) implements ErrorCode {
    }
}
