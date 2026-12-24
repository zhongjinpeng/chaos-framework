package com.chaos.autoconfigure.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chaos.audit.AuditEventPublisher;
import com.chaos.authorization.actuate.AuthorizationSessionsEndpoint;
import com.chaos.authorization.captcha.CaptchaController;
import com.chaos.authorization.captcha.CaptchaImageGenerator;
import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.captcha.CaptchaStore;
import com.chaos.authorization.core.AuthorizationProductionSafetyChecker;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.core.RegisteredClientIds;
import com.chaos.authorization.kickout.AuthorizationKickoutService;
import com.chaos.authorization.kickout.AuthorizationSessionOperations;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.kickout.InMemoryAuthorizationSessionRegistry;
import com.chaos.authorization.kickout.NoopAuthorizationKickoutService;
import com.chaos.authorization.sms.DefaultSmsCodeService;
import com.chaos.authorization.sms.SmsCodeController;
import com.chaos.authorization.sms.SmsSender;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.NoopJwtRevocationService;
import com.chaos.security.redis.authorization.RedisJwkSource;
import com.chaos.security.redis.authorization.RedisOAuth2AuthorizationService;
import com.chaos.security.redis.authorization.RedisRegisteredClientRepository;
import com.chaos.test.redis.InMemoryRedisTemplates;
import com.nimbusds.jose.jwk.source.JWKSource;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.web.SecurityFilterChain;

/**
 * 授权服务器自动装配测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ChaosAuthorizationAutoConfigurationTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosAuthorizationAutoConfiguration.class))
            .withPropertyValues(
                    "chaos.authorization.client.registrations.management.secret={noop}management-secret")
            .withBean("authorizationServerSecurityFilterChain", Object.class, Object::new)
            .withBean("authorizationServerDefaultSecurityFilterChain", Object.class, Object::new);

    /**
     * 注册客户端主键必须跨重启稳定。
     */
    @Test
    void shouldKeepRegisteredClientIdStableAcrossRestarts() {
        contextRunner
                .withPropertyValues(
                        "chaos.authorization.client.registrations.iam.secret={noop}iam-secret")
                .run(first -> {
                    String firstId = first.getBean(RegisteredClientRepository.class)
                            .findByClientId("iam").getId();
                    assertThat(firstId).isEqualTo(RegisteredClientIds.stableId("iam"));

                    contextRunner
                            .withPropertyValues(
                                    "chaos.authorization.client.registrations.iam.secret={noop}iam-secret")
                            .run(second -> assertThat(second.getBean(RegisteredClientRepository.class)
                                    .findByClientId("iam").getId()).isEqualTo(firstId));
                });
    }

    /**
     * Chaos 配置中的多个客户端和授权类型必须由同一个仓储统一注册。
     */
    @Test
    void shouldRegisterMultipleStandardClientsWithConfiguredGrantTypes() {
        contextRunner
                .withPropertyValues(
                        "chaos.authorization.client.registrations.management.secret={noop}management-secret",
                        "chaos.authorization.client.registrations.management.grant-types[0]=password",
                        "chaos.authorization.client.registrations.management.grant-types[1]=refresh_token",
                        "chaos.authorization.client.registrations.management.grant-types[2]=client_credentials",
                        "chaos.authorization.client.registrations.management.scopes[0]=read",
                        "chaos.authorization.client.registrations.web.secret={noop}web-secret",
                        "chaos.authorization.client.registrations.web.grant-types[0]=password",
                        "chaos.authorization.client.registrations.web.grant-types[1]=refresh_token",
                        "chaos.authorization.client.registrations.web.scopes[0]=read")
                .run(context -> {
                    RegisteredClientRepository repository = context.getBean(RegisteredClientRepository.class);
                    RegisteredClient management = repository.findByClientId("management");
                    RegisteredClient web = repository.findByClientId("web");

                    assertThat(management).isNotNull();
                    assertThat(management.getId()).isEqualTo(RegisteredClientIds.stableId("management"));
                    assertThat(management.getAuthorizationGrantTypes()).contains(
                            new AuthorizationGrantType("password"),
                            AuthorizationGrantType.REFRESH_TOKEN,
                            AuthorizationGrantType.CLIENT_CREDENTIALS);
                    assertThat(web).isNotNull();
                    assertThat(web.getId()).isEqualTo(RegisteredClientIds.stableId("web"));
                    assertThat(repository.findByClientId("chaos-client")).isNull();
                });
    }

    /**
     * store-type=redis 时注册 Redis 客户端仓储，并把 registrations 中的客户端写进去。
     */
    @Test
    void shouldRegisterRedisClientRepositoryAndSeedConfiguredClients() {
        contextRunner
                .withPropertyValues(
                        "chaos.authorization.client.store-type=redis",
                        "chaos.authorization.client.registrations.redis-client.secret={noop}redis-secret")
                .withBean("redisTemplate", org.springframework.data.redis.core.RedisTemplate.class,
                        InMemoryRedisTemplates::create)
                .run(context -> {
                    RegisteredClientRepository repository =
                            context.getBean(RegisteredClientRepository.class);
                    assertThat(repository).isInstanceOf(RedisRegisteredClientRepository.class);
                    assertThat(repository.findByClientId("redis-client")).isNotNull();
                    assertThat(repository.findById(RegisteredClientIds.stableId("redis-client")))
                            .isNotNull();
                    assertThat(context.getBean(OAuth2AuthorizationService.class))
                            .isInstanceOf(RedisOAuth2AuthorizationService.class);
                });
    }

    /**
     * store-type=jdbc 时使用标准 SQL 初始化表结构，并幂等种子化 YAML 客户端（含 token.type=redis -> REFERENCE）。
     */
    @Test
    void shouldSeedJdbcRegisteredClientsIdempotentlyWithReferenceTokenFormat() {
        String dbName = "auth_jdbc_" + UUID.randomUUID().toString().replace("-", "");
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-authorization-schema-h2.sql"))
                .execute(dataSource);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);

        WebApplicationContextRunner jdbcRunner = contextRunner
                .withPropertyValues(
                        "chaos.authorization.client.store-type=jdbc",
                        "chaos.authorization.token.type=redis",
                        "chaos.authorization.client.registrations.jdbc-client.secret={noop}jdbc-secret")
                .withBean(DataSource.class, () -> dataSource)
                .withBean(JdbcOperations.class, () -> jdbcTemplate)
                .withBean("redisTemplate", org.springframework.data.redis.core.RedisTemplate.class,
                        InMemoryRedisTemplates::create);

        jdbcRunner.run(first -> {
            RegisteredClientRepository repo = first.getBean(RegisteredClientRepository.class);
            assertThat(repo).isInstanceOf(JdbcRegisteredClientRepository.class);
            RegisteredClient seeded = repo.findByClientId("jdbc-client");
            assertThat(seeded).isNotNull();
            assertThat(seeded.getTokenSettings().getAccessTokenFormat()).isEqualTo(OAuth2TokenFormat.REFERENCE);
        });

        // 第二次重启验证幂等写入不抛主键冲突
        jdbcRunner
                .withPropertyValues(
                        "chaos.authorization.token.type=jwt",
                        "chaos.authorization.authorization-store-type=jdbc")
                .run(second -> {
                    assertThat(second.getBean(OAuth2AuthorizationService.class))
                            .isInstanceOf(JdbcOAuth2AuthorizationService.class);
                    assertThat(second.getBean(OAuth2AuthorizationConsentService.class))
                            .isInstanceOf(JdbcOAuth2AuthorizationConsentService.class);
                });
    }

    /**
     * 在真实 SecurityAutoConfiguration 下必须同时注册协议端点链与兜底安全链（无需业务手写 @EnableWebSecurity），
     * 并按开关装配会话端点、短信发码控制器及 Redis 共享 JWK 源。
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldRegisterBothSecurityFilterChainsSessionEndpointSmsAndRedisJwk() {
        Map<String, String> jwkBacking = new HashMap<>();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> jwkBacking.get(inv.getArgument(0)));
        when(valueOps.setIfAbsent(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> jwkBacking.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null);

        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration.class,
                        SecurityAutoConfiguration.class,
                        ServletWebSecurityAutoConfiguration.class,
                        ChaosAuthorizationAutoConfiguration.class))
                .withBean(com.chaos.authorization.core.ChaosAuthorizationUserService.class,
                        () -> mock(com.chaos.authorization.core.ChaosAuthorizationUserService.class))
                .withBean(StringRedisTemplate.class, () -> redisTemplate)
                .withBean(SmsSender.class, () -> (tenant, mobile, code, ttl) -> { })
                .withPropertyValues(
                        "chaos.authorization.client.registrations.management.secret={noop}management-secret",
                        "chaos.authorization.session-endpoint.enabled=true",
                        "chaos.authorization.sms.send-endpoint-enabled=true",
                        "chaos.authorization.jwk.store-type=redis",
                        "chaos.authorization.jwk.redis-encryption-migrate=true")
                .run(context -> {
                    assertThat(context.getBeansOfType(SecurityFilterChain.class))
                            .containsKeys(
                                    "authorizationServerSecurityFilterChain",
                                    "authorizationServerDefaultSecurityFilterChain");
                    assertThat(context).hasSingleBean(AuthorizationSessionOperations.class);
                    assertThat(context).hasSingleBean(AuthorizationSessionsEndpoint.class);
                    assertThat(context).hasSingleBean(DefaultSmsCodeService.class);
                    assertThat(context).hasSingleBean(SmsCodeController.class);
                    assertThat(context.getBean(JWKSource.class)).isInstanceOf(RedisJwkSource.class);
                    assertThat(((RedisJwkSource) context.getBean(JWKSource.class)).isMigratePlaintext()).isTrue();
                });
    }

    /**
     * 客户端配置中声明的自定义 grant 必须出现在该客户端的授权类型里。
     */
    @Test
    void shouldRegisterConfiguredCustomGrantTypes() {
        AuthorizationGrantType custom = new AuthorizationGrantType("wechat_ticket");

        contextRunner
                .withPropertyValues(
                        "chaos.authorization.client.registrations.custom.secret={noop}custom-secret",
                        "chaos.authorization.client.registrations.custom.grant-types[0]=wechat_ticket")
                .run(context -> {
                    RegisteredClient client = context.getBean(RegisteredClientRepository.class)
                            .findByClientId("custom");
                    assertThat(client.getAuthorizationGrantTypes()).contains(custom);
                });
    }

    /**
     * 未声明客户端时必须快速失败，不能隐式生成 chaos-client。
     */
    @Test
    void shouldFailWhenNoClientRegistrationIsConfigured() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosAuthorizationAutoConfiguration.class))
                .withBean("authorizationServerSecurityFilterChain", Object.class, Object::new)
                .withBean("authorizationServerDefaultSecurityFilterChain", Object.class, Object::new)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(ChaosDiagnosticException.class)
                            .hasMessageContaining("client.registrations");
                });
    }

    /**
     * 默认安全链匿名白名单不应暴露 /actuator/info 与 /actuator/prometheus，用户可通过 permit-all-paths 显式追加。
     */
    @Test
    void shouldExcludeActuatorInfoAndPrometheusFromDefaultPermitPathsAndAllowCustomAdditions() {
        ChaosAuthorizationProperties defaults = new ChaosAuthorizationProperties();
        String[] defaultPaths = ChaosAuthorizationAutoConfiguration.resolveDefaultChainPermitPaths(defaults);

        assertThat(defaultPaths)
                .contains("/login", "/error", "/actuator/health/**")
                .doesNotContain("/actuator/info", "/actuator/prometheus");

        contextRunner
                .withPropertyValues("chaos.authorization.permit-all-paths[0]=/actuator/prometheus",
                        "chaos.authorization.permit-all-paths[1]=public/status")
                .run(context -> {
                    ChaosAuthorizationProperties bound = context.getBean(ChaosAuthorizationProperties.class);
                    assertThat(ChaosAuthorizationAutoConfiguration.resolveDefaultChainPermitPaths(bound))
                            .contains("/login", "/error", "/actuator/health/**",
                                    "/actuator/prometheus", "/public/status")
                            .doesNotContain("/actuator/info");
                });
    }

    /**
     * 授权码流程 / OIDC 的新开关默认全部关闭；全部打开并接入统一登录会话后过滤器链仍能正常构建。
     */
    @Test
    void shouldKeepOidcExtensionsOffByDefaultAndBuildChainWhenEnabled() {
        ChaosAuthorizationProperties defaults = new ChaosAuthorizationProperties();
        assertThat(defaults.getLoginPage()).isEmpty();
        assertThat(defaults.getConsentPage()).isEmpty();
        assertThat(defaults.getIntrospection().getRequiredScope()).isEmpty();
        assertThat(defaults.getOidc().isUserInfoEnabled()).isFalse();
        assertThat(defaults.getOidc().getBackChannelLogout().isEnabled()).isFalse();
        assertThat(defaults.getAuthorizationCode().isKickoutEnabled()).isFalse();
        assertThat(defaults.getRateLimit().getUserIpTrustedClients()).isEmpty();

        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(
                    com.chaos.authorization.oidc.OidcBackChannelLogoutService.class);
        });

        contextRunner
                .withBean(com.chaos.authorization.oidc.AuthorizationEndpointPrincipalResolver.class,
                        () -> (request, endpoint) -> java.util.Optional.empty())
                .withPropertyValues(
                        "chaos.authorization.login-page=/sso/login?theme=dark",
                        "chaos.authorization.consent-page=/sso/consent",
                        "chaos.authorization.introspection.required-scope=introspect",
                        "chaos.authorization.oidc.user-info-enabled=true",
                        "chaos.authorization.oidc.back-channel-logout.enabled=true",
                        "chaos.authorization.authorization-code.kickout-enabled=true",
                        "chaos.authorization.rate-limit.user-ip-trusted-clients[0]=bff")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(
                            com.chaos.authorization.oidc.OidcBackChannelLogoutService.class);
                    assertThat(ChaosAuthorizationAutoConfiguration.resolveDefaultChainPermitPaths(
                            context.getBean(ChaosAuthorizationProperties.class)))
                            .contains("/sso/login")
                            .doesNotContain("/sso/consent");
                });
    }

    /**
     * Redis 存储模式缺少 RedisTemplate 时必须抛出结构化 ChaosDiagnosticException。
     */
    @Test
    void shouldThrowChaosDiagnosticExceptionWhenRedisStoreMissingRedisTemplate() {
        contextRunner
                .withPropertyValues("chaos.authorization.client.store-type=redis")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(ChaosDiagnosticException.class)
                            .hasMessageContaining("Redis client store mode");
                });
    }

    /**
     * 本地开发默认配置应注册内存实现，保持示例开箱即用。
     */
    @Test
    void shouldRegisterDevelopmentDefaults() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChaosAuthorizationProperties.class);
            assertThat(context).hasSingleBean(RegisteredClientRepository.class);
            assertThat(context).hasSingleBean(OAuth2AuthorizationService.class);
            assertThat(context).hasSingleBean(OAuth2AuthorizationConsentService.class);
            assertThat(context).hasSingleBean(AuthorizationSessionRegistry.class);
            assertThat(context).hasSingleBean(AuthorizationKickoutService.class);
            assertThat(context).hasSingleBean(AuthorizationSessionOperations.class);
            assertThat(context).hasSingleBean(JwtRevocationService.class);
            assertThat(context).hasSingleBean(AuthorizationProductionSafetyChecker.class);
            assertThat(context).hasSingleBean(com.chaos.authorization.password.LoginFailureLimiter.class);
            assertThat(context.getBean(RegisteredClientRepository.class))
                .isInstanceOf(InMemoryRegisteredClientRepository.class);
            assertThat(context.getBean(OAuth2AuthorizationService.class))
                .isInstanceOf(InMemoryOAuth2AuthorizationService.class);
            assertThat(context.getBean(OAuth2AuthorizationConsentService.class))
                .isInstanceOf(InMemoryOAuth2AuthorizationConsentService.class);
            assertThat(context.getBean(AuthorizationSessionRegistry.class))
                .isInstanceOf(InMemoryAuthorizationSessionRegistry.class);
            assertThat(context.getBean(AuthorizationKickoutService.class))
                .isInstanceOf(NoopAuthorizationKickoutService.class);
            assertThat(context.getBean(JwtRevocationService.class))
                .isInstanceOf(NoopJwtRevocationService.class);
        });
    }

    /**
     * 认证端点配额：默认启用；无 Redis 时退化为内存限流，有 StringRedisTemplate 时使用 Redis 共享计数，
     * 容器中已有分布式 RateLimiter 时直接复用，可整体关闭。
     */
    @Test
    void shouldRegisterAuthorizationRateLimiterWithBestAvailableBackend() {
        contextRunner.run(context -> assertThat(context.getBean(
                        com.chaos.authorization.ratelimit.AuthorizationRateLimiter.class).rateLimiter())
                .isInstanceOf(com.chaos.core.ratelimit.support.InMemoryRateLimiter.class));

        contextRunner
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .run(context -> assertThat(context.getBean(
                                com.chaos.authorization.ratelimit.AuthorizationRateLimiter.class).rateLimiter())
                        .isInstanceOf(com.chaos.security.redis.authorization.RedisAuthorizationRateLimiter.class));

        com.chaos.core.ratelimit.RateLimiter distributed = ctx -> true;
        contextRunner
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .withBean(com.chaos.core.ratelimit.RateLimiter.class, () -> distributed)
                .run(context -> assertThat(context.getBean(
                                com.chaos.authorization.ratelimit.AuthorizationRateLimiter.class).rateLimiter())
                        .isSameAs(distributed));

        contextRunner
                .withPropertyValues("chaos.authorization.rate-limit.enabled=false")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(com.chaos.authorization.ratelimit.AuthorizationRateLimiter.class));
    }

    /**
     * 开启图形验证码时应完整注册生成、存储、服务和公开端点。
     */
    @Test
    void shouldRegisterCaptchaWhenEnabled() {
        contextRunner
                .withPropertyValues("chaos.authorization.captcha.enabled=true")
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(CaptchaImageGenerator.class);
                    assertThat(context).hasSingleBean(CaptchaStore.class);
                    assertThat(context).hasSingleBean(CaptchaService.class);
                    assertThat(context).hasSingleBean(CaptchaController.class);
                });
    }

    /**
     * 生产模式识别危险内存和 Noop Bean 后必须阻止启动。
     */
    @Test
    void shouldFailOnUnsafeAuthorizationBeansInProductionMode() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> {
                    AuthorizationProductionSafetyChecker checker =
                            context.getBean(AuthorizationProductionSafetyChecker.class);

                    assertThatThrownBy(() -> checker.run(new DefaultApplicationArguments()))
                            .isInstanceOf(IllegalStateException.class);
                });
    }

    /**
     * 迁移期应允许逐项放宽危险默认实现，便于业务分阶段替换。
     */
    @Test
    void shouldAllowUnsafeAuthorizationBeansWhenExplicitlyAllowed() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.production-safety.allowed-unsafe-defaults=memory-authorization-store,"
                                + "noop-jwt-revocation-service,noop-audit-publisher,localhost-issuer,"
                                + "noop-client-secret,generated-jwk"
                )
                .run(context -> {
                    AuthorizationProductionSafetyChecker checker =
                            context.getBean(AuthorizationProductionSafetyChecker.class);

                    assertThatCode(() -> checker.run(new DefaultApplicationArguments()))
                            .doesNotThrowAnyException();
                });
    }

    /**
     * 启用互踢时，生产模式发现本地内存会话索引必须阻止启动。
     */
    @Test
    void shouldFailOnMemorySessionRegistryWhenKickoutEnabledInProductionMode() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.authorization.kickout.enabled=true",
                        "chaos.production-safety.allowed-unsafe-defaults=memory-authorization-store,"
                                + "noop-jwt-revocation-service,noop-audit-publisher"
                )
                .run(context -> {
                    AuthorizationProductionSafetyChecker checker =
                            context.getBean(AuthorizationProductionSafetyChecker.class);

                    assertThatThrownBy(() -> checker.run(new DefaultApplicationArguments()))
                            .isInstanceOf(IllegalStateException.class);
                });
    }

    /**
     * 生产安全检查器应在实际 Bean 创建后获取 Bean，避免注册期拿不到目标类型。
     */
    @Test
    void shouldCreateSafetyCheckerWithActualBeanInstances() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .withUserConfiguration(ProductionModeConfiguration.class)
                .run(context -> {
                    AuthorizationProductionSafetyChecker checker =
                            context.getBean(AuthorizationProductionSafetyChecker.class);

                    assertThatThrownBy(() -> checker.run(new DefaultApplicationArguments()))
                            .isInstanceOf(IllegalStateException.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class ProductionModeConfiguration {

        @Bean
        AuthorizationProductionSafetyChecker checker(
                ChaosAuthorizationProperties properties,
                Environment environment,
                DefaultListableBeanFactory beanFactory) {
            ChaosAuthorizationAutoConfiguration autoConfiguration = new ChaosAuthorizationAutoConfiguration();
            return autoConfiguration.authorizationProductionSafetyChecker(
                    properties,
                    environment,
                    beanFactory.getBeanProvider(RegisteredClientRepository.class),
                    beanFactory.getBeanProvider(OAuth2AuthorizationService.class),
                    beanFactory.getBeanProvider(OAuth2AuthorizationConsentService.class),
                    beanFactory.getBeanProvider(AuthorizationSessionRegistry.class),
                    beanFactory.getBeanProvider(AuthorizationKickoutService.class),
                    beanFactory.getBeanProvider(JwtRevocationService.class),
                    beanFactory.getBeanProvider(AuditEventPublisher.class),
                    beanFactory.getBeanProvider(com.chaos.authorization.ratelimit.AuthorizationRateLimiter.class)
            );
        }
    }
}
