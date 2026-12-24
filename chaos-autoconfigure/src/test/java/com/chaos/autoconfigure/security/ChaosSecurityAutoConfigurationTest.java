package com.chaos.autoconfigure.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import com.chaos.autoconfigure.audit.ChaosAuditAutoConfiguration;
import com.chaos.autoconfigure.diagnostics.ChaosDiagnosticsAutoConfiguration;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.security.access.AccessExpressionEvaluator;
import com.chaos.security.access.AccessSubjectFactory;
import com.chaos.security.access.PermissionResolver;
import com.chaos.security.access.RequireAccessAspect;
import com.chaos.security.access.env.RequestContextContributor;
import com.chaos.security.access.env.ServletRequestContextContributor;
import com.chaos.security.access.env.TimeContextContributor;
import com.chaos.security.api.access.AccessSubject;
import com.chaos.security.api.access.AuthorizationDecision;
import com.chaos.security.api.access.AuthorizationResource;
import com.chaos.security.api.access.CompositeAuthorizationPolicy;
import com.chaos.security.api.access.AuthorizationManager;
import com.chaos.security.api.access.AuthorizationRequest;
import com.chaos.security.api.access.PermissionAuthorizationService;
import com.chaos.security.api.access.RbacAuthorizationPolicy;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.auth.LoginUserProvider;
import com.chaos.security.api.datascope.DataScopeAuthorizationService;
import com.chaos.security.api.signature.ApiCredentialProvider;
import com.chaos.security.api.signature.ApiSignatureVerifier;
import com.chaos.security.api.signature.InMemoryNonceStore;
import com.chaos.security.api.signature.NonceStore;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.config.ChaosSecurityProperties;
import com.chaos.security.permission.PermissionCheckService;
import com.sun.net.httpserver.HttpServer;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.web.SecurityFilterChain;

/**
 * 安全自动装配测试。
 */
class ChaosSecurityAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ChaosAuditAutoConfiguration.class,
                    ChaosSecurityAutoConfiguration.class
            ));

    /**
     * 资源服务器默认应关闭 HTTP Basic；非 Web 上下文不应创建 servlet 过滤器链。
     */
    @Test
    void httpBasicShouldBeDisabledByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChaosSecurityProperties.class);
            ChaosSecurityProperties properties = context.getBean(ChaosSecurityProperties.class);
            assertThat(properties.isHttpBasicEnabled()).isFalse();
            assertThat(properties.getPermitAll()).containsExactly("/actuator/health/**");
            assertThat(context.getBean(ChaosResourceServerProperties.class).getType())
                    .isEqualTo(ChaosResourceServerProperties.TokenType.JWT);
            assertThat(context).doesNotHaveBean(SecurityFilterChain.class);
            assertThat(context).hasSingleBean(RbacAuthorizationPolicy.class);
            assertThat(context).hasSingleBean(AuthorizationManager.class);
            assertThat(context).hasSingleBean(PermissionAuthorizationService.class);
            assertThat(context).hasSingleBean(DataScopeAuthorizationService.class);
            assertThat(context).hasSingleBean(PermissionCheckService.class);
            assertThat(context).hasSingleBean(LoginUserProvider.class);
        });
    }

    /**
     * 迁移期应允许显式开启 HTTP Basic。
     */
    @Test
    void httpBasicCanBeEnabledExplicitly() {
        contextRunner.withPropertyValues("chaos.security.http-basic-enabled=true")
                .run(context -> assertThat(context.getBean(ChaosSecurityProperties.class).isHttpBasicEnabled()).isTrue());
    }

    /**
     * 默认 RBAC admin 角色应支持配置覆盖。
     */
    @Test
    void rbacAdminRolesCanBeConfigured() {
        contextRunner.withPropertyValues("chaos.security.access.admin-roles[0]=super_admin")
                .run(context -> {
                    AuthorizationManager manager = context.getBean(AuthorizationManager.class);
                    AccessSubject subject = new AccessSubject(
                            "1001",
                            "alice",
                            "tenant-a",
                            Set.of("super_admin"),
                            Set.of(),
                            Map.of()
                    );

                    assertThat(manager.isAllowed(AuthorizationRequest.of(subject, "order:delete"))).isTrue();
                });
    }

    /**
     * 生产模式发现空 JWT 撤销服务时默认阻断启动，避免注销后的 token 在生产环境继续有效。
     */
    @Test
    void shouldRejectNoopJwtRevocationServiceInProductionMode() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed());
    }

    /**
     * 显式关闭 fail-fast 后只告警，保留灰度迁移期间的逃生开关。
     */
    @Test
    void shouldOnlyWarnAboutNoopJwtRevocationServiceWhenFailFastDisabled() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.production-safety.fail-fast=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ChaosSecurityProperties.class);
                });
    }

    /**
     * opaque introspection 缺少凭据时给出具体配置项。
     */
    @Test
    void shouldExplainMissingOpaqueCredentials() {
        contextRunner.withPropertyValues("spring.security.oauth2.resourceserver.opaquetoken.introspection-uri=http://auth:9000/oauth2/introspect")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageStartingWith("问题：资源服务 opaque token introspection 缺少客户端凭据")
                        .hasMessageContaining("spring.security.oauth2.resourceserver.opaquetoken.client-secret"));
    }

    /**
     * introspection 的 Basic 凭据必须先编码，否则含 {@code +}、{@code %} 的密钥认证失败。
     */
    @Test
    void shouldFormEncodeIntrospectionClientCredentials() throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/oauth2/introspect", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION));
            byte[] body = "{\"active\":true,\"sub\":\"1001\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String prefix = "spring.security.oauth2.resourceserver.opaquetoken.";
            contextRunner.withPropertyValues(
                            prefix + "introspection-uri=http://127.0.0.1:" + server.getAddress().getPort()
                                    + "/oauth2/introspect",
                            prefix + "client-id=svc",
                            prefix + "client-secret=a+b%c/d=")
                    .run(context -> context.getBean(OpaqueTokenIntrospector.class).introspect("token-1"));
        } finally {
            server.stop(0);
        }
        assertThat(authorization.get())
                .isEqualTo("Basic " + HttpHeaders.encodeBasicAuth("svc", "a%2Bb%25c%2Fd%3D", null));
    }

    /**
     * 默认上下文应注册全套 RBAC/ABAC 组件；非 Web 上下文不注册 Servlet 环境属性贡献者。
     */
    @Test
    void shouldRegisterAccessControlBeansByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(CompositeAuthorizationPolicy.class);
            assertThat(context).hasSingleBean(PermissionResolver.class);
            assertThat(context).hasSingleBean(AccessSubjectFactory.class);
            assertThat(context).hasSingleBean(AccessExpressionEvaluator.class);
            assertThat(context).hasBean("chaosRequireAccessAdvisor");
            assertThat(context).hasBean("chaosPermissionAdvisor");
            assertThat(context).hasBean("chaosDataScopeAdvisor");
            assertThat(context).hasSingleBean(TimeContextContributor.class);
            assertThat(context).hasSingleBean(RequestContextContributor.class);
            assertThat(context).doesNotHaveBean(ServletRequestContextContributor.class);
            assertThat(context.getBean(CompositeAuthorizationPolicy.class).size()).isZero();
        });
    }

    /**
     * 配置的 ABAC DENY 策略应能否决 RBAC 的放行。
     */
    @Test
    void configuredAbacPolicyShouldVetoRbacAllow() {
        contextRunner.withPropertyValues(
                        "chaos.security.access.policies[0].id=deny-external-network",
                        "chaos.security.access.policies[0].effect=DENY",
                        "chaos.security.access.policies[0].actions[0]=order:read",
                        "chaos.security.access.policies[0].conditions[0].left=environment.network",
                        "chaos.security.access.policies[0].conditions[0].operator=EQ",
                        "chaos.security.access.policies[0].conditions[0].values[0]=external")
                .run(context -> {
                    AuthorizationManager manager = context.getBean(AuthorizationManager.class);
                    AccessSubject subject = subject(Set.of("user"), Set.of("order:read"));

                    assertThat(manager.isAllowed(AuthorizationRequest.of(subject, "order:read"))).isTrue();
                    assertThat(manager.decide(AuthorizationRequest.of(
                            subject,
                            "order:read",
                            AuthorizationResource.NONE,
                            Map.of("network", "external"))).policyId()).isEqualTo("deny-external-network");
                });
    }

    /**
     * 组内合并算法只影响配置策略之间的关系。
     */
    @Test
    void combiningAlgorithmShouldApplyAmongConfiguredPolicies() {
        ApplicationContextRunner runner = contextRunner.withPropertyValues(
                "chaos.security.access.policies[0].id=deny-weekend",
                "chaos.security.access.policies[0].effect=DENY",
                "chaos.security.access.policies[0].actions[0]=order:read",
                "chaos.security.access.policies[0].conditions[0].left=environment.dayOfWeek",
                "chaos.security.access.policies[0].conditions[0].operator=IN",
                "chaos.security.access.policies[0].conditions[0].values[0]=SATURDAY",
                "chaos.security.access.policies[1].id=allow-support",
                "chaos.security.access.policies[1].actions[0]=order:read",
                "chaos.security.access.policies[1].conditions[0].left=subject.roles",
                "chaos.security.access.policies[1].conditions[0].operator=IN",
                "chaos.security.access.policies[1].conditions[0].values[0]=support");
        AccessSubject support = subject(Set.of("support"), Set.of());
        AuthorizationRequest weekendRequest = AuthorizationRequest.of(
                support,
                "order:read",
                AuthorizationResource.NONE,
                Map.of("dayOfWeek", "SATURDAY"));

        runner.run(context -> assertThat(context.getBean(AuthorizationManager.class).isAllowed(weekendRequest))
                .isFalse());
        runner.withPropertyValues("chaos.security.access.combining-algorithm=ALLOW_OVERRIDES")
                .run(context -> assertThat(context.getBean(AuthorizationManager.class).isAllowed(weekendRequest))
                        .isTrue());
    }

    /**
     * 角色继承与权限通配应可通过配置开启。
     */
    @Test
    void roleHierarchyAndWildcardPermissionShouldApply() {
        // 默认超级管理员角色是 platform:super-admin，继承它的角色同样放行
        contextRunner.withPropertyValues("chaos.security.access.role-hierarchy.root[0]=platform:super-admin")
                .run(context -> {
                    AuthorizationManager manager = context.getBean(AuthorizationManager.class);

                    assertThat(manager.isAllowed(AuthorizationRequest.of(
                            subject(Set.of("root"), Set.of()), "order:delete"))).isTrue();
                    assertThat(manager.isAllowed(AuthorizationRequest.of(
                            subject(Set.of("user"), Set.of("order:*")), "order:read"))).isTrue();
                });
    }

    /**
     * 关闭通配后，order:* 不再覆盖 order:read。
     */
    @Test
    void wildcardPermissionCanBeDisabled() {
        contextRunner.withPropertyValues("chaos.security.access.wildcard-permission-enabled=false")
                .run(context -> assertThat(context.getBean(AuthorizationManager.class).isAllowed(
                        AuthorizationRequest.of(subject(Set.of("user"), Set.of("order:*")), "order:read")))
                        .isFalse());
    }

    /**
     * 策略配置写错时启动失败，并给出配置路径与改法。
     */
    @Test
    void invalidPolicyShouldFailStartupWithDiagnostic() {
        contextRunner.withPropertyValues(
                        "chaos.security.access.policies[0].id=bad",
                        "chaos.security.access.policies[0].actions[0]=order:read",
                        "chaos.security.access.policies[0].conditions[0].left=subject.tenantId",
                        "chaos.security.access.policies[0].conditions[0].operator=IN")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("缺少比较值")
                        .hasMessageContaining("chaos.security.access.policies[0].conditions[0].values"));
    }

    /**
     * 自定义权限解析器补全的权限，对 @Permission 与 SecurityUtils 同样生效。
     */
    @Test
    void customPermissionResolverShouldApplyToPermissionChecks() {
        contextRunner.withBean(PermissionResolver.class, () -> user -> Set.of("order:read"))
                .run(context -> {
                    LoginUser user = new LoginUser("1001", "alice", "tenant-a", Set.of("user"), Set.of());

                    assertThat(context.getBean(PermissionAuthorizationService.class)
                            .hasPermission(Optional.of(user), "order:read")).isTrue();
                    assertThat(context.getBean(PermissionCheckService.class)
                            .hasPermission(Optional.of(user), "order:delete")).isFalse();
                });
    }

    /**
     * 业务侧自定义的授权组件应覆盖框架默认实现。
     */
    @Test
    void customAccessBeansShouldBackOffFrameworkDefaults() {
        contextRunner
                .withBean(AuthorizationManager.class, () -> request -> AuthorizationDecision.allow("custom", "test"))
                .run(context -> {
                    assertThat(context).hasSingleBean(AuthorizationManager.class);
                    assertThat(context.getBean(AuthorizationManager.class).decide(
                            AuthorizationRequest.of(AccessSubject.ANONYMOUS, "anything")).policyId())
                            .isEqualTo("custom");
                });
    }

    private AccessSubject subject(Set<String> roles, Set<String> permissions) {
        return new AccessSubject("1001", "alice", "tenant-a", roles, permissions, Map.of());
    }

    /**
     * 开放 API 签名默认关闭；开启后按配置注册凭据、nonce 存储与校验器。
     */
    @Test
    void apiSignatureShouldBeWiredWhenEnabled() {
        contextRunner.run(context -> assertThat(context).doesNotHaveBean(ApiSignatureVerifier.class));
        contextRunner.withPropertyValues(
                        "chaos.security.api-signature.enabled=true",
                        "chaos.security.api-signature.clients[0].app-key=partner-a",
                        "chaos.security.api-signature.clients[0].secret=partner-secret",
                        "chaos.security.api-signature.clients[0].tenant-id=tenant-a",
                        "chaos.security.api-signature.clients[0].permissions=order:read")
                .run(context -> {
                    assertThat(context).hasSingleBean(ApiSignatureVerifier.class);
                    assertThat(context.getBean(NonceStore.class)).isInstanceOf(InMemoryNonceStore.class);
                    assertThat(context.getBean(ApiCredentialProvider.class).find("partner-a"))
                            .hasValueSatisfying(credential -> {
                                assertThat(credential.tenantId()).isEqualTo("tenant-a");
                                assertThat(credential.permissions()).containsExactly("order:read");
                            });
                });
    }

    /**
     * 生产模式下开启签名却只有内存 nonce 存储时阻断启动：多实例部署无法阻止跨实例重放。
     */
    @Test
    void shouldRejectInMemoryNonceStoreInProductionMode() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        ChaosAuditAutoConfiguration.class,
                        ChaosSecurityAutoConfiguration.class,
                        ChaosDiagnosticsAutoConfiguration.class))
                .withBean(JwtRevocationService.class, () -> new JwtRevocationService() {
                    @Override
                    public boolean isRevoked(String tokenId) {
                        return false;
                    }

                    @Override
                    public void revoke(String tokenId, java.time.Duration ttl) {
                    }
                })
                .withPropertyValues(
                         "chaos.production-safety.production-mode=true",
                         "chaos.security.api-signature.enabled=true")
                 .run(context -> assertThat(context).hasFailed()
                         .getFailure().hasStackTraceContaining("InMemoryNonceStore"));
     }

     @Test
     void shouldBindServiceDelegationPropertiesAndMountFilterInServletSecurityChain() {
         new org.springframework.boot.test.context.runner.WebApplicationContextRunner()
                 .withConfiguration(AutoConfigurations.of(
                         org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration.class,
                         org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration.class,
                         org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration.class,
                         ChaosAuditAutoConfiguration.class,
                         ChaosSecurityAutoConfiguration.class))
                 .withBean(org.springframework.security.oauth2.jwt.JwtDecoder.class,
                         () -> token -> org.springframework.security.oauth2.jwt.Jwt.withTokenValue(token)
                                 .header("alg", "RS256")
                                 .subject("gw")
                                 .build())
                 .withPropertyValues(
                         "chaos.security.service-delegation.enabled=true",
                         "chaos.security.service-delegation.require-operator=false",
                         "chaos.security.service-delegation.callers.gateway-client.name=gateway",
                         "chaos.security.service-delegation.callers.gateway-client.path-prefixes[0]=/internal/orders")
                 .run(context -> {
                     assertThat(context).hasSingleBean(SecurityFilterChain.class);
                     SecurityFilterChain chain = context.getBean(SecurityFilterChain.class);
                     assertThat(chain.getFilters())
                             .anyMatch(filter -> filter instanceof com.chaos.security.service.ServiceDelegationFilter);
                     ChaosSecurityProperties.ServiceDelegation delegation =
                             context.getBean(ChaosSecurityProperties.class).getServiceDelegation();
                     assertThat(delegation.isRequireOperator()).isFalse();
                     assertThat(delegation.toCallerMap()).containsKey("gateway-client");
                     assertThat(delegation.getRequiredScope()).isEqualTo("internal.delegate");
                     assertThat(delegation.getPaths()).containsExactly("/internal/**");
                 });
     }

     @Test
     void shouldRejectInvalidOpaqueTokenCacheMaxSizeViaBeanValidation() {
         contextRunner
                 .withConfiguration(AutoConfigurations.of(
                         org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration.class))
                 .withPropertyValues("chaos.security.token.opaque.cache-max-size=0")
                 .run(context -> assertThat(context).hasFailed());
     }
 
     @Test
     @SuppressWarnings("unchecked")
     void shouldRequireExpClaimOnServletJwts() {
         new org.springframework.boot.test.context.runner.WebApplicationContextRunner()
                 .withConfiguration(AutoConfigurations.of(
                         org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration.class,
                         org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration.class,
                         org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration.class,
                         ChaosAuditAutoConfiguration.class,
                         ChaosSecurityAutoConfiguration.class))
                 .withBean(org.springframework.security.oauth2.jwt.JwtDecoder.class,
                         () -> token -> org.springframework.security.oauth2.jwt.Jwt.withTokenValue(token)
                                 .header("alg", "RS256")
                                 .subject("gw")
                                 .build())
                 .run(context -> {
                     org.springframework.security.oauth2.core.OAuth2TokenValidator<org.springframework.security.oauth2.jwt.Jwt>
                             validator = context.getBean("chaosJwtExpirationRequiredValidator",
                                     org.springframework.security.oauth2.core.OAuth2TokenValidator.class);
                     org.springframework.security.oauth2.jwt.Jwt.Builder base =
                             org.springframework.security.oauth2.jwt.Jwt.withTokenValue("t").header("alg", "RS256")
                                     .subject("1001");
                     assertThat(validator.validate(base.build()).hasErrors()).isTrue();
                     assertThat(validator.validate(base.expiresAt(java.time.Instant.now().plusSeconds(60)).build())
                             .hasErrors()).isFalse();
                 });
     }

     @Test
     void shouldRegisterSignatureBodyCachingFilterBeforeFormContentFilter() {
         new org.springframework.boot.test.context.runner.WebApplicationContextRunner()
                 .withConfiguration(AutoConfigurations.of(
                         org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration.class,
                         org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration.class,
                         org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration.class,
                         ChaosAuditAutoConfiguration.class,
                         ChaosSecurityAutoConfiguration.class))
                 .withBean(org.springframework.security.oauth2.jwt.JwtDecoder.class,
                         () -> token -> org.springframework.security.oauth2.jwt.Jwt.withTokenValue(token)
                                 .header("alg", "RS256")
                                 .subject("gw")
                                 .build())
                 .withPropertyValues("chaos.security.api-signature.enabled=true")
                 .run(context -> {
                     org.springframework.boot.web.servlet.FilterRegistrationBean<?> registration = context.getBean(
                             "apiSignatureBodyCachingFilter", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
                     assertThat(registration.getOrder()).isLessThan(
                             org.springframework.boot.servlet.filter.OrderedFormContentFilter.DEFAULT_ORDER);
                     // XssFilter 排在 Integer.MIN_VALUE + 20，必须包在请求体缓存包装外层
                     assertThat(registration.getOrder()).isLessThan(Integer.MIN_VALUE + 20);
                 });
     }
 }
