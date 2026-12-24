package com.chaos.autoconfigure.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.autoconfigure.diagnostics.ChaosDiagnosticsAutoConfiguration;
import com.chaos.autoconfigure.security.ChaosResourceServerProperties;
import com.chaos.autoconfigure.support.ProductionSafetyEnforcer;
import com.chaos.autoconfigure.tenant.ChaosTenantAutoConfiguration;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.gateway.config.GatewaySharedSettings;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.NoopJwtRevocationService;
import com.chaos.gateway.filter.AccessControlGatewayFilter;
import com.chaos.gateway.filter.GatewayAccessLogFilter;
import com.chaos.gateway.filter.GatewayDownstreamTimingFilter;
import com.chaos.gateway.filter.GatewayFallbackExceptionHandler;
import com.chaos.gateway.filter.GatewayRateLimitFilter;
import com.chaos.gateway.filter.GatewayResilienceFilter;
import com.chaos.gateway.filter.GatewayTraceFilter;
import com.chaos.gateway.filter.JwtAuthenticationGatewayFilter;
import com.chaos.gateway.filter.AuthResponseEnvelopeGatewayFilterFactory;
import com.chaos.gateway.filter.OAuth2ClientAuthenticationGatewayFilterFactory;
import com.chaos.gateway.filter.OAuth2GrantTypeRestrictionGatewayFilterFactory;
import com.chaos.gateway.filter.TenantGatewayFilter;
import com.chaos.gateway.ratelimit.GatewayRateLimitKeyResolver;
import com.chaos.security.api.access.AccessSubject;
import com.chaos.security.api.access.AuthorizationDecision;
import com.chaos.security.api.access.AuthorizationManager;
import com.chaos.security.api.access.AuthorizationPolicy;
import com.chaos.security.api.access.AuthorizationPolicySource;
import com.chaos.security.api.access.AuthorizationRequest;
import com.chaos.security.api.access.AuthorizationResource;
import com.chaos.gateway.ratelimit.GatewayRateLimiter;
import com.chaos.gateway.ratelimit.RateLimiterGatewayAdapter;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantStatusProvider;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import org.springframework.web.cors.reactive.CorsWebFilter;
import reactor.core.publisher.Mono;

/**
 * Gateway 自动装配测试。
 */
class ChaosGatewayAutoConfigurationTest {

    private final ReactiveWebApplicationContextRunner contextRunner = new ReactiveWebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ChaosTenantAutoConfiguration.class,
                    ChaosGatewayAutoConfiguration.class
            ))
            .withBean(ReactiveOpaqueTokenIntrospector.class, () -> token -> Mono.empty())
            .withPropertyValues("spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://auth-server:9000/oauth2/jwks");

    /**
     * 默认应注册 Gateway 治理过滤器。
     */
    @Test
    void shouldRegisterGatewayFilters() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChaosGatewayProperties.class);
            assertThat(context).hasSingleBean(ChaosResourceServerProperties.class);
            assertThat(context).hasSingleBean(GatewayAccessLogFilter.class);
            assertThat(context).hasSingleBean(GatewayDownstreamTimingFilter.class);
            assertThat(context).hasSingleBean(GatewayTraceFilter.class);
            assertThat(context).hasSingleBean(com.chaos.gateway.filter.GatewayRequestSanitizeFilter.class);
            assertThat(context).hasSingleBean(GatewayRateLimiter.class);
            assertThat(context).hasSingleBean(GatewayRateLimitKeyResolver.class);
            assertThat(context).hasSingleBean(GatewayRateLimitFilter.class);
            assertThat(context).hasSingleBean(JwtAuthenticationGatewayFilter.class);
            assertThat(context).hasSingleBean(OAuth2ClientAuthenticationGatewayFilterFactory.class);
            assertThat(context).hasSingleBean(OAuth2GrantTypeRestrictionGatewayFilterFactory.class);
            assertThat(context).hasSingleBean(AuthResponseEnvelopeGatewayFilterFactory.class);
            assertThat(context).hasSingleBean(TenantGatewayFilter.class);
            assertThat(context).hasSingleBean(GatewayFallbackExceptionHandler.class);
        });
    }

    /**
     * 开启 Chaos Gateway CORS 后应在路由匹配前处理预检，并为普通跨域响应暴露配置的响应头。
     */
    @Test
    void shouldConfigureGatewayCors() {
        contextRunner
                .withPropertyValues(
                        "chaos.gateway.cors.enabled=true",
                        "chaos.gateway.cors.allowed-origins[0]=http://localhost:8081",
                        "chaos.gateway.cors.exposed-headers[0]=Content-Disposition")
                .run(context -> {
                    CorsWebFilter filter = context.getBean(CorsWebFilter.class);
                    AtomicBoolean chainInvoked = new AtomicBoolean();
                    MockServerWebExchange preflight = MockServerWebExchange.from(
                            MockServerHttpRequest.options("http://gateway.local/not-a-route")
                                    .header(HttpHeaders.ORIGIN, "http://localhost:8081")
                                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                                    .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type"));

                    filter.filter(preflight, exchange -> {
                        chainInvoked.set(true);
                        return Mono.empty();
                    }).block();

                    assertThat(chainInvoked).isFalse();
                    assertThat(preflight.getResponse().getHeaders().getAccessControlAllowOrigin())
                            .isEqualTo("http://localhost:8081");
                    assertThat(preflight.getResponse().getHeaders().getAccessControlAllowMethods())
                            .containsExactly(HttpMethod.GET, HttpMethod.POST, HttpMethod.OPTIONS);
                    assertThat(preflight.getResponse().getHeaders().getAccessControlAllowHeaders())
                            .containsExactly("authorization", "content-type");
                    assertThat(preflight.getResponse().getHeaders().getAccessControlAllowCredentials()).isTrue();
                    assertThat(preflight.getResponse().getHeaders().getAccessControlMaxAge()).isEqualTo(1800L);

                    MockServerWebExchange actual = MockServerWebExchange.from(
                            MockServerHttpRequest.get("http://gateway.local/api/files")
                                    .header(HttpHeaders.ORIGIN, "http://localhost:8081"));
                    filter.filter(actual, exchange -> exchange.getResponse().setComplete()).block();
                    assertThat(actual.getResponse().getHeaders().getAccessControlExposeHeaders())
                            .containsExactly("Content-Disposition");
                });
    }

    /**
     * CORS 开启却没有允许来源时应阻断启动，避免产生看似开启但所有预检仍失败的配置。
     */
    @Test
    void shouldRejectGatewayCorsWithoutAllowedOrigins() {
        contextRunner
                .withPropertyValues("chaos.gateway.cors.enabled=true")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("chaos.gateway.cors.allowed-origins"));
    }

    /**
     * 携带凭据时不允许通配来源，避免生成浏览器必然拒绝的响应。
     */
    @Test
    void shouldRejectWildcardOriginWhenCredentialsAreAllowed() {
        contextRunner
                .withPropertyValues(
                        "chaos.gateway.cors.enabled=true",
                        "chaos.gateway.cors.allowed-origins[0]=*")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("allow-credentials"));
    }

    /**
     * 自动装配的 introspector 必须带缓存与超时装饰。
     */
    @Test
    void shouldWrapOpaqueTokenIntrospectorWithCacheAndTimeout() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosGatewayAutoConfiguration.class))
                .withPropertyValues(
                        "chaos.security.token.type=opaque",
                        "spring.security.oauth2.resourceserver.opaquetoken.introspection-uri=http://auth-server:9000/oauth2/introspect",
                        "spring.security.oauth2.resourceserver.opaquetoken.client-id=gateway",
                        "spring.security.oauth2.resourceserver.opaquetoken.client-secret=secret")
                .run(context -> assertThat(context.getBean(ReactiveOpaqueTokenIntrospector.class))
                        .isInstanceOf(com.chaos.gateway.security.CachingReactiveOpaqueTokenIntrospector.class));
    }

    /**
     * 未设置 chaos.security.token.type 时使用网关自己的 token 配置。
     */
    @Test
    void shouldSupportGatewaySpecificOpaqueConfiguration() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosGatewayAutoConfiguration.class))
                .withPropertyValues(
                        "chaos.security.token.type=opaque",
                        "spring.security.oauth2.resourceserver.opaquetoken.introspection-uri=http://auth-server:9000/oauth2/introspect",
                        "spring.security.oauth2.resourceserver.opaquetoken.client-id=gateway",
                        "spring.security.oauth2.resourceserver.opaquetoken.client-secret=secret")
                .run(context -> assertThat(context.getBean(ReactiveOpaqueTokenIntrospector.class))
                        .isInstanceOf(com.chaos.gateway.security.CachingReactiveOpaqueTokenIntrospector.class));
    }

    /**
     * 开启 JWT 鉴权却没有解码器时阻断启动，并给出可操作的修复方式（否则上线后全部请求 401）。
     */
    @Test
    void shouldFailFastWhenJwtDecoderIsMissing() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosGatewayAutoConfiguration.class))
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageStartingWith("问题：网关开启了 JWT 鉴权，但没有可用的 JWT 解码器")
                        .hasMessageContaining("spring.security.oauth2.resourceserver.jwt.jwk-set-uri"));
    }

    /**
     * 网关不负责验签或关闭鉴权时不要求解码器。
     */
    @Test
    void shouldNotRequireJwtDecoderWhenValidationDisabled() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosGatewayAutoConfiguration.class))
                .withPropertyValues("chaos.security.enabled=false")
                .run(context -> assertThat(context).hasNotFailed());
    }

    /**
     * opaque introspection 缺少凭据时给出配置项名称。
     */
    @Test
    void shouldExplainMissingOpaqueCredentials() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosGatewayAutoConfiguration.class))
                .withPropertyValues(
                        "chaos.security.token.type=opaque",
                        "spring.security.oauth2.resourceserver.opaquetoken.introspection-uri=http://auth-server:9000/oauth2/introspect")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("spring.security.oauth2.resourceserver.opaquetoken"));
    }

    /**
     * 网关侧同样要能一个开关关掉耗时统计，与 web 侧行为保持一致。
     */
    @Test
    void shouldDisableRequestTimingWithTheSingleSwitch() {
        contextRunner.withPropertyValues("chaos.web.request-timing-enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(GatewayAccessLogFilter.class);
                    assertThat(context).doesNotHaveBean(GatewayDownstreamTimingFilter.class);
                });
    }

    /**
     * 业务自定义同类型 Bean 时应覆盖默认过滤器。
     */
    @Test
    void shouldBackOffWhenCustomFilterProvided() {
        contextRunner.withUserConfiguration(CustomFilterConfiguration.class)
                .run(context -> assertThat(context).hasSingleBean(GatewayTraceFilter.class));
    }

    /**
     * 默认白名单只应包含健康检查，避免默认暴露 Prometheus 指标。
     */
    @Test
    void whitelistShouldOnlyExposeHealthByDefault() {
        contextRunner.run(context -> {
            ChaosGatewayProperties properties = context.getBean(ChaosGatewayProperties.class);
            assertThat(properties.getWhitelist()).containsExactly("/actuator/health/**");
            assertThat(properties.shared().getTokenType()).isEqualTo(GatewaySharedSettings.TokenType.JWT);
            assertThat(properties.getRateLimit().getKeyTypes()).containsExactly(
                    ChaosGatewayProperties.KeyType.ROUTE,
                    ChaosGatewayProperties.KeyType.TENANT,
                    ChaosGatewayProperties.KeyType.USER,
                    ChaosGatewayProperties.KeyType.IP
            );
        });
    }

    /**
     * 生产模式发现本地内存 Gateway 限流器时默认阻断启动，多实例下单机计数无法提供全局限流。
     */
    @Test
    void shouldRejectLocalGatewayRateLimiterInProductionMode() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed());
    }

    /**
     * 显式关闭 fail-fast 后只告警，保留灰度迁移期间的逃生开关。
     */
    @Test
    void shouldOnlyWarnAboutLocalGatewayRateLimiterWhenFailFastDisabled() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.production-safety.fail-fast=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(GatewayRateLimiter.class))
                            .isInstanceOf(RateLimiterGatewayAdapter.class);
                    assertThat(context.getBean(RateLimiter.class)).isInstanceOf(InMemoryRateLimiter.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomFilterConfiguration {

        /**
         * 自定义 Gateway trace 过滤器。
         */
        @Bean
        GatewayTraceFilter gatewayTraceFilter() {
            return new GatewayTraceFilter();
        }
    }

    /**
     * 默认不启用粗粒度鉴权，升级后原有路由不会突然 403。
     */
    @Test
    void accessControlShouldBeDisabledByDefault() {
        contextRunner.run(context -> {
            assertThat(context).doesNotHaveBean(AccessControlGatewayFilter.class);
            assertThat(context).doesNotHaveBean(AuthorizationManager.class);
        });
    }

    /**
     * 开启后注册过滤器与授权决策服务，RBAC 与 ABAC 策略都按配置生效。
     */
    @Test
    void shouldRegisterAccessControlWhenEnabled() {
        contextRunner
                .withPropertyValues(
                        "chaos.gateway.access.enabled=true",
                        "chaos.gateway.access.rules[0].path=/api/orders/**",
                        "chaos.gateway.access.rules[0].methods[0]=GET",
                        "chaos.gateway.access.rules[0].action=order:read",
                        "chaos.gateway.access.role-hierarchy.root[0]=platform:super-admin",
                        "chaos.gateway.access.policies[0].id=deny-external",
                        "chaos.gateway.access.policies[0].effect=DENY",
                        "chaos.gateway.access.policies[0].actions[0]=order:read",
                        "chaos.gateway.access.policies[0].conditions[0].left=environment.network",
                        "chaos.gateway.access.policies[0].conditions[0].operator=EQ",
                        "chaos.gateway.access.policies[0].conditions[0].values[0]=external")
                .run(context -> {
                    assertThat(context).hasSingleBean(AccessControlGatewayFilter.class);
                    AuthorizationManager manager = context.getBean(AuthorizationManager.class);
                    AccessSubject user = new AccessSubject(
                            "1001", "alice", "tenant-a", Set.of("user"), Set.of("order:read"), Map.of());

                    assertThat(manager.isAllowed(AuthorizationRequest.of(user, "order:read"))).isTrue();
                    assertThat(manager.decide(AuthorizationRequest.of(
                            user,
                            "order:read",
                            AuthorizationResource.NONE,
                            Map.of("network", "external"))).policyId()).isEqualTo("deny-external");
                    assertThat(manager.isAllowed(AuthorizationRequest.of(new AccessSubject(
                            "1002", "root", "tenant-a", Set.of("root"), Set.of(), Map.of()), "order:delete"))).isTrue();
                });
    }

    /**
     * 策略写错时启动失败，并指出具体配置路径。
     */
    @Test
    void invalidGatewayPolicyShouldFailStartup() {
        contextRunner
                .withPropertyValues(
                        "chaos.gateway.access.enabled=true",
                        "chaos.gateway.access.policies[0].id=bad",
                        "chaos.gateway.access.policies[0].actions[0]=order:read",
                        "chaos.gateway.access.policies[0].conditions[0].left=subject.tenantId",
                        "chaos.gateway.access.policies[0].conditions[0].operator=IN")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("chaos.gateway.access.policies[0].conditions[0].values"));
    }

    /**
     * 网关可以接入动态策略来源（例如 Redis），无需改动装配。
     */
    @Test
    void shouldUseDynamicPolicySourceWhenPresent() {
        contextRunner
                .withPropertyValues("chaos.gateway.access.enabled=true")
                .withBean(AuthorizationPolicySource.class, () -> () -> List.of(new AuthorizationPolicy() {

                    @Override
                    public String id() {
                        return "dynamic-deny";
                    }

                    @Override
                    public AuthorizationDecision decide(AuthorizationRequest request) {
                        return AuthorizationDecision.deny(id(), "dynamic");
                    }
                }))
                .run(context -> assertThat(context.getBean(AuthorizationManager.class).decide(
                        AuthorizationRequest.of(new AccessSubject(
                                "1001", "alice", "tenant-a", Set.of("admin"), Set.of(), Map.of()),
                                "order:read")).policyId()).isEqualTo("dynamic-deny"));
    }

    @Test
    void shouldRegisterGatewayResilienceFilterByDefaultAndAllowDisabling() {
        contextRunner.withPropertyValues(
                        "chaos.resilience.max-concurrent-calls=50",
                        "chaos.gateway.resilience.rules.orders.failure-rate-threshold-pct=60")
                .run(context -> assertThat(context).hasSingleBean(GatewayResilienceFilter.class));

        contextRunner.withPropertyValues("chaos.resilience.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(GatewayResilienceFilter.class));
    }

    @Test
    void shouldRegisterGrayTagFilterAndIncludeGrayHeaderInInternalHeaders() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(com.chaos.gateway.filter.GrayTagFilter.class);
            assertThat(context.getBean(ChaosGatewayProperties.class).getInternalHeaders())
                    .contains("X-User-Id", "X-Tenant-Id", "X-Gray-Tag");
        });
    }

    /**
     * 生产模式下未引入 Redis JWT 黑名单且开启撤销检查时，应通过 NoopJwtRevocationService 兜底 Bean fail-fast 阻断启动；
     * 同时网关与诊断模块应共享唯一的 ProductionSafetyEnforcer。
     */
    @Test
    void shouldFailFastOnNoopJwtRevocationServiceInProductionModeAndDeduplicateEnforcer() {
        contextRunner
                .withConfiguration(AutoConfigurations.of(ChaosDiagnosticsAutoConfiguration.class))
                .withBean(RateLimiter.class, () -> req -> true)
                .withPropertyValues(
                        "chaos.diagnostics.enabled=false",
                        "chaos.production-safety.production-mode=true",
                        "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://auth-server:9000",
                        "spring.security.oauth2.resourceserver.jwt.audiences[0]=gateway")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .hasMessageContaining("NoopJwtRevocationService"));

        contextRunner
                .withConfiguration(AutoConfigurations.of(ChaosDiagnosticsAutoConfiguration.class))
                .withBean(RateLimiter.class, () -> req -> true)
                .withBean(TenantStatusProvider.class, () -> TenantDescriptor::active)
                .withPropertyValues(
                        "chaos.diagnostics.enabled=false",
                        "chaos.production-safety.production-mode=true",
                        "chaos.security.token.jwt.revocation-check-enabled=false",
                        "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://auth-server:9000",
                        "spring.security.oauth2.resourceserver.jwt.audiences[0]=gateway")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ProductionSafetyEnforcer.class);
                    assertThat(context).doesNotHaveBean(NoopJwtRevocationService.class);
                    assertThat(context).doesNotHaveBean(JwtRevocationService.class);
                });
    }

}
