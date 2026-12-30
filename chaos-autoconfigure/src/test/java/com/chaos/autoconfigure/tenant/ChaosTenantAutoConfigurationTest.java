package com.chaos.autoconfigure.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.tenant.NoopTenantStatusProvider;
import com.chaos.tenant.TenantAccessValidator;
import com.chaos.tenant.TenantContext;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import com.chaos.tenant.access.PlanTenantAccessAuthorizer;
import com.chaos.tenant.access.RequireTenantAccess;
import com.chaos.tenant.access.TenantAccessAuthorizer;
import com.chaos.tenant.reactive.ReactiveTenantAccessWebFilter;
import com.chaos.tenant.reactive.ReactiveTenantPolicyWebFilter;
import com.chaos.tenant.redis.RedisTenantStatusProvider;
import com.chaos.tenant.servlet.TenantAccessServletFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 租户治理自动装配测试。
 */
class ChaosTenantAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosTenantAutoConfiguration.class));

    @AfterEach
    void tearDown() {
        RequestContext.clear();
        TenantContext.clear();
    }

    @Test
    void shouldRegisterDefaultTenantBeans() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChaosTenantProperties.class);
            assertThat(context).hasSingleBean(TenantStatusProvider.class);
            assertThat(context).hasSingleBean(TenantAccessValidator.class);
        });
    }

    @Test
    void shouldBackOffWhenCustomTenantStatusProviderProvided() {
        contextRunner.withUserConfiguration(CustomTenantConfiguration.class)
                .run(context -> assertThat(context).hasSingleBean(TenantStatusProvider.class));
    }

    @Test
    void shouldDisableTenantAutoConfiguration() {
        contextRunner.withPropertyValues("chaos.tenant.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(TenantStatusProvider.class);
                    assertThat(context).doesNotHaveBean(TenantAccessValidator.class);
                });
    }

    @Test
    void shouldRejectNoopTenantStatusProviderInProduction() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasStackTraceContaining("NoopTenantStatusProvider"));
    }

    /** 启用后不再使用空实现，生产环境可以启动。 */
    @Test
    void shouldReadTenantStatusFromRedisInProduction() {
        contextRunner.withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .withPropertyValues("chaos.production-safety.production-mode=true",
                        "chaos.tenant.redis-status.enabled=true",
                        "chaos.tenant.redis-status.key-prefix=test:tenant:")
                .run(context -> assertThat(context).hasNotFailed()
                        .getBean(TenantStatusProvider.class).isInstanceOf(RedisTenantStatusProvider.class));
    }

    /** 前缀写错会让全部租户变成未知状态，因此不提供默认值。 */
    @Test
    void shouldRequireKeyPrefixForRedisTenantStatus() {
        contextRunner.withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .withPropertyValues("chaos.tenant.redis-status.enabled=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasStackTraceContaining("chaos.tenant.redis-status.key-prefix"));
    }

    @Test
    void shouldAllowNoopTenantStatusProviderWithMigrationOverride() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.production-safety.allow-unsafe-defaults=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(TenantStatusProvider.class))
                            .isInstanceOf(NoopTenantStatusProvider.class);
                });
    }

    @Test
    void shouldRegisterServletFilterOnlyWhenEnabled() {
        WebApplicationContextRunner webRunner = new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosTenantAutoConfiguration.class));
        webRunner.run(context -> assertThat(context).doesNotHaveBean("tenantAccessServletFilter"));
        webRunner.withPropertyValues("chaos.tenant.filter.enabled=true")
                .run(context -> assertThat(context).hasBean("tenantAccessServletFilter"));
    }

    @Test
    void shouldRegisterReactiveFilterOnlyWhenEnabledAndOutsideGateway() {
        ReactiveWebApplicationContextRunner reactiveRunner = new ReactiveWebApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader(org.springframework.cloud.gateway.filter.GlobalFilter.class))
                .withConfiguration(AutoConfigurations.of(ChaosTenantAutoConfiguration.class));

        reactiveRunner.run(context -> assertThat(context).doesNotHaveBean(ReactiveTenantAccessWebFilter.class));
        reactiveRunner.withPropertyValues("chaos.tenant.filter.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(ReactiveTenantAccessWebFilter.class));

        // 存在网关 GlobalFilter 时不注册 ReactiveTenantAccessWebFilter
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosTenantAutoConfiguration.class))
                .withPropertyValues("chaos.tenant.filter.enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(ReactiveTenantAccessWebFilter.class));
    }

    @Test
    void shouldInjectChaosMetricsIntoTenantPolicyAccessInterceptor() {
        List<String> recorded = new ArrayList<>();
        ChaosMetrics metrics = (name, tags) -> recorded.add(name + "{" + String.join(",", tags) + "}");
        WebApplicationContextRunner webRunner = new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosTenantAutoConfiguration.class))
                .withBean(ChaosMetrics.class, () -> metrics)
                .withBean(TenantAccessAuthorizer.class, () -> (policy, tenantId) -> false);

        webRunner.run(context -> {
            WebMvcConfigurer configurer = context.getBean("chaosTenantPolicyWebMvcConfigurer", WebMvcConfigurer.class);
            List<HandlerInterceptor> registered = new ArrayList<>();
            InterceptorRegistry registry = new InterceptorRegistry() {
                @Override
                public InterceptorRegistration addInterceptor(HandlerInterceptor interceptor) {
                    registered.add(interceptor);
                    return super.addInterceptor(interceptor);
                }
            };
            configurer.addInterceptors(registry);
            assertThat(registered).hasSize(1);

            RequestContext.setTenantId("tenant-denied");
            HandlerMethod hm = new HandlerMethod(
                    new PolicyGuardedController(),
                    PolicyGuardedController.class.getDeclaredMethod("exportReport"));
            assertThatThrownBy(() -> registered.get(0).preHandle(
                    new MockHttpServletRequest("GET", "/reports"),
                    new MockHttpServletResponse(),
                    hm))
                    .isInstanceOf(BizException.class);
            assertThat(recorded)
                    .containsExactly(ChaosMeterNames.TENANT_DENIED + "{source,policy,reason,policy}");
        });
    }

    @Test
    void servletFilterShouldValidateTenantStatusAndClearContext() throws Exception {
        TenantStatusProvider provider = tenantId -> "frozen".equals(tenantId)
                ? new TenantDescriptor(tenantId, TenantStatus.FROZEN, TenantPlan.empty(), TenantIsolationMode.SHARED_SCHEMA)
                : TenantDescriptor.active(tenantId);
        TenantAccessServletFilter filter = new TenantAccessServletFilter(
                new TenantAccessValidator(provider, true), List.of("/actuator/**"));

        RequestContext.setTenantId("frozen");
        MockHttpServletResponse denied = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/orders"), denied, (req, res) -> { });
        assertThat(denied.getStatus()).isEqualTo(403);

        RequestContext.setTenantId("tenant-a");
        AtomicReference<String> observed = new AtomicReference<>();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/orders"), new MockHttpServletResponse(),
                (req, res) -> observed.set(TenantContext.current().map(TenantDescriptor::tenantId).orElse("")));
        assertThat(observed).hasValue("tenant-a");
        assertThat(TenantContext.current()).isEmpty();
    }

    static class PolicyGuardedController {

        @RequireTenantAccess("enterprise-export")
        public String exportReport() {
            return "ok";
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomTenantConfiguration {

        @Bean
        TenantStatusProvider tenantStatusProvider() {
            return tenantId -> null;
        }
    }

    /**
     * 没有自定义判定器时注解仍必须生效，不能静默放行。
     */
    @Test
    void shouldEnforceTenantAccessAnnotationWithoutCustomAuthorizer() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosTenantAutoConfiguration.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(PlanTenantAccessAuthorizer.class);
                    assertThat(context).hasBean("chaosTenantPolicyWebMvcConfigurer");
                });
        new ReactiveWebApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader("org.springframework.cloud.gateway"))
                .withConfiguration(AutoConfigurations.of(ChaosTenantAutoConfiguration.class))
                .run(context -> assertThat(context).hasSingleBean(ReactiveTenantPolicyWebFilter.class));
    }

    @Test
    void shouldAutoConfigurePlatformTenantContextConfigurableAuthorizerAndCustomDeniedCode() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosTenantAutoConfiguration.class))
                .withPropertyValues(
                        "chaos.tenant.platform-tenant-id=root-tenant",
                        "chaos.tenant.policy.enforce=true",
                        "chaos.tenant.policy.denied-error-code=COMMON_TENANT_ACCESS_FORBIDDEN",
                        "chaos.tenant.policy.denied-message=当前租户无权访问该接口",
                        "chaos.tenant.policy.mappings[PLATFORM]=PLATFORM",
                        "chaos.tenant.policy.mappings[ORGANIZATION]=ORGANIZATION",
                        "chaos.tenant.policy.mappings[PUBLIC_SUBMIT]=ORGANIZATION",
                        "chaos.tenant.policy.mappings[SHARED]=SHARED",
                        "chaos.tenant.policy.mappings[PUBLIC_READ]=SHARED",
                        "chaos.tenant.policy.mappings[PUBLIC]=PUBLIC")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    com.chaos.tenant.PlatformTenantContext tenantContext =
                            context.getBean(com.chaos.tenant.PlatformTenantContext.class);
                    assertThat(tenantContext.platformTenantId()).isEqualTo("root-tenant");
                    assertThat(tenantContext.isPlatformTenant("root-tenant")).isTrue();
                    assertThat(tenantContext.isPlatformTenant("org-a")).isFalse();

                    TenantAccessAuthorizer authorizer = context.getBean(TenantAccessAuthorizer.class);
                    assertThat(authorizer)
                            .isInstanceOf(com.chaos.tenant.access.ConfigurableTenantAccessAuthorizer.class);
                    assertThat(authorizer.isAllowed("PLATFORM", "root-tenant")).isTrue();
                    assertThat(authorizer.isAllowed("PLATFORM", "org-a")).isFalse();
                    assertThat(authorizer.isAllowed("PUBLIC_SUBMIT", "org-a")).isTrue();
                    assertThat(authorizer.isAllowed("PUBLIC_SUBMIT", "root-tenant")).isFalse();
                    assertThat(authorizer.isAllowed("PUBLIC_READ", "org-a")).isTrue();
                    assertThat(authorizer.isAllowed("PUBLIC", "")).isTrue();

                    com.chaos.tenant.access.TenantAccessDeniedHandler deniedHandler =
                            context.getBean(com.chaos.tenant.access.TenantAccessDeniedHandler.class);
                    RuntimeException denied = deniedHandler.accessDenied("PLATFORM", "org-a");
                    assertThat(denied).isInstanceOf(BizException.class);
                    BizException biz = (BizException) denied;
                    assertThat(biz.errorCode().code()).isEqualTo("COMMON_TENANT_ACCESS_FORBIDDEN");
                    assertThat(biz.getMessage()).isEqualTo("当前租户无权访问该接口");
                });
    }

    @Test
    void shouldUseLoginUserProviderForPlatformTenantContextWhenPresent() {
        com.chaos.security.api.auth.LoginUser user = new com.chaos.security.api.auth.LoginUser(
                "u1", "alice", "root-tenant", java.util.Set.of(), java.util.Set.of());
        contextRunner
                .withBean(com.chaos.security.api.auth.LoginUserProvider.class, () -> () -> java.util.Optional.of(user))
                .withPropertyValues("chaos.tenant.platform-tenant-id=root-tenant")
                .run(context -> {
                    com.chaos.tenant.PlatformTenantContext tenantContext =
                            context.getBean(com.chaos.tenant.PlatformTenantContext.class);
                    assertThat(tenantContext.currentTenantId()).isEqualTo("root-tenant");
                    assertThat(tenantContext.isPlatformTenant()).isTrue();
                });
    }
}
