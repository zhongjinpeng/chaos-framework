package com.chaos.autoconfigure.authorization;

import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.authorization.actuate.AuthorizationSessionsEndpoint;
import com.chaos.authorization.captcha.AwtCaptchaImageGenerator;
import com.chaos.authorization.captcha.CaptchaController;
import com.chaos.authorization.captcha.CaptchaImageGenerator;
import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.captcha.CaptchaStore;
import com.chaos.authorization.captcha.DefaultCaptchaService;
import com.chaos.authorization.code.SendCodeClientAuthenticator;
import com.chaos.authorization.core.AuthorizationProductionSafetyChecker;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.core.RegisteredClientIds;
import com.chaos.authorization.core.RejectingChaosAuthorizationUserService;
import com.chaos.authorization.email.DefaultEmailCodeService;
import com.chaos.authorization.mfa.MfaLoginGate;
import com.chaos.authorization.mfa.MfaTokenErrorResponseHandler;
import com.chaos.authorization.email.EmailCodeController;
import com.chaos.authorization.email.EmailCodeGrantAuthenticationHandler;
import com.chaos.authorization.email.EmailCodeStore;
import com.chaos.authorization.email.EmailCodeVerifier;
import com.chaos.authorization.email.EmailSender;
import com.chaos.authorization.email.InMemoryEmailCodeStore;
import com.chaos.authorization.email.MailEmailSender;
import com.chaos.authorization.grant.ChaosAuthorizationCodeAuthenticationConverter;
import com.chaos.authorization.grant.ChaosAuthorizationCodeAuthenticationProvider;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.ChaosGrantAuthenticationConverter;
import com.chaos.authorization.grant.ChaosGrantAuthenticationHandler;
import com.chaos.authorization.grant.ChaosGrantAuthenticationProvider;
import com.chaos.authorization.kickout.AuthorizationKickoutService;
import com.chaos.authorization.kickout.AuthorizationSessionOperations;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.kickout.AuthorizationTokenRevoker;
import com.chaos.authorization.kickout.InMemoryAuthorizationSessionRegistry;
import com.chaos.authorization.kickout.IndexedAuthorizationKickoutService;
import com.chaos.authorization.kickout.NoopAuthorizationKickoutService;
import com.chaos.authorization.logout.ChaosLogoutController;
import com.chaos.authorization.oidc.AuthorizationEndpointPrincipalFilter;
import com.chaos.authorization.oidc.AuthorizationEndpointPrincipalResolver;
import com.chaos.authorization.oidc.AuthorizationEndpointSessionBindingProvider;
import com.chaos.authorization.oidc.IntrospectionErrorResponseHandler;
import com.chaos.authorization.oidc.LocalAccessTokenIntrospector;
import com.chaos.authorization.oidc.LoginPageAuthenticationEntryPoint;
import com.chaos.authorization.oidc.LoginUserInfoMapper;
import com.chaos.authorization.oidc.OidcBackChannelLogoutService;
import com.chaos.authorization.oidc.OidcLogoutResponseHandler;
import com.chaos.authorization.oidc.OidcUserInfoClaimsCustomizer;
import com.chaos.authorization.oidc.ScopeRestrictedIntrospectionAuthenticationProvider;
import com.chaos.authorization.oidc.UserInfoBearerTokenResolver;
import com.chaos.authorization.password.InMemoryLoginFailureLimiter;
import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.authorization.password.PasswordGrantAuthenticationHandler;
import com.chaos.authorization.ratelimit.AuthorizationRateLimiter;
import com.chaos.authorization.ratelimit.RateLimitAwareTokenErrorResponseHandler;
import com.chaos.authorization.ratelimit.RateQuota;
import com.chaos.authorization.sms.DefaultSmsCodeService;
import com.chaos.authorization.sms.InMemorySmsCodeStore;
import com.chaos.authorization.sms.SmsCodeController;
import com.chaos.authorization.sms.SmsCodeGrantAuthenticationHandler;
import com.chaos.authorization.sms.SmsCodeStore;
import com.chaos.authorization.sms.SmsCodeVerifier;
import com.chaos.authorization.sms.SmsSender;
import com.chaos.authorization.token.ChaosRefreshTokenAuthenticationProvider;
import com.chaos.authorization.token.ChaosTokenCustomizer;
import com.chaos.authorization.token.ChaosTokenRevocationAuthenticationProvider;
import com.chaos.authorization.token.InMemoryRefreshTokenTombstoneStore;
import com.chaos.authorization.token.RefreshTokenTombstoneStore;
import com.chaos.authorization.token.SigningKeySource;
import com.chaos.autoconfigure.redis.RedisSerializationSupport;
import com.chaos.autoconfigure.security.ChaosSecurityAutoConfiguration;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.net.ForwardedClientIpResolver;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.NoopJwtRevocationService;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.MailSender;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.config.annotation.web.configuration.OAuth2AuthorizationServerConfiguration;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2RefreshTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.http.HttpStatus;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

/**
 * Authorization starter 自动装配。
 *
 * <p>显式声明先于资源服务器安全自动装配和 Spring Boot 默认安全/授权服务器自动装配执行，
 * 保证授权服务器端点过滤器链（{@code @Order(1)}）稳定优先注册，而不是依赖自动装配类名的字母顺序。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration"
}, beforeName = {
        "com.chaos.autoconfigure.security.ChaosSecurityAutoConfiguration",
        "org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration",
        "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
        "org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerAutoConfiguration"
})
@ConditionalOnClass(value = OAuth2AuthorizationServerConfigurer.class, name = "com.chaos.authorization.core.ChaosAuthorizationProperties")
// 授权服务器过滤器链依赖 Servlet 栈的 HttpSecurity；非 Web 或响应式应用中不应装配。
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(ChaosAuthorizationProperties.class)
public class ChaosAuthorizationAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosAuthorizationAutoConfiguration.class);

    /**
     * Redis / JDBC 存储都是可选依赖：只在类路径存在时才调用对应的创建入口（见 {@link AuthorizationRedisStores}）。
     */
    private static final boolean REDIS_PRESENT =
            AuthorizationRedisStores.isPresent(ChaosAuthorizationAutoConfiguration.class.getClassLoader());

    private static final boolean JDBC_PRESENT =
            AuthorizationJdbcStores.isPresent(ChaosAuthorizationAutoConfiguration.class.getClassLoader());

    @Autowired(required = false)
    private BeanFactory autowiredBeanFactory;

    private static void requireRedis(String mode) {
        if (!REDIS_PRESENT) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "授权服务器启用了 " + mode + "，但类路径缺少 Redis 支持",
                    mode + " requires spring-data-redis and chaos-security-redis on the classpath",
                    "引入 com.chaos:chaos-redis-starter（或 spring-boot-starter-data-redis 与 com.chaos:chaos-security-redis），"
                            + "或将对应存储模式改为 memory/jdbc"));
        }
    }

    private static void requireJdbc(String mode) {
        if (!JDBC_PRESENT) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "授权服务器启用了 " + mode + "，但类路径缺少 JDBC 支持",
                    mode + " requires spring-jdbc on the classpath",
                    "引入 spring-boot-starter-jdbc（或 com.chaos:chaos-mybatis-starter）并配置数据源，"
                            + "或将对应存储模式改为 memory/redis"));
        }
    }

    /**
     * 注册授权服务器安全过滤器链，并接入自定义 grant_type 处理流程。
     */
    @Bean
    @Order(1)
    @ConditionalOnMissingBean(name = "authorizationServerSecurityFilterChain")
    public SecurityFilterChain authorizationServerSecurityFilterChain(
            HttpSecurity http,
            List<ChaosGrantAuthenticationHandler> handlers,
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<?> tokenGenerator,
            AuthorizationKickoutService kickoutService,
            AuthorizationSessionRegistry sessionRegistry,
            JwtRevocationService jwtRevocationService,
            ChaosAuthorizationProperties properties,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
            Environment environment) throws Exception {
        AuditEventPublisher auditEventPublisher =
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new);
        BeanFactory effectiveBeanFactory = resolveBeanFactory(http);
        ChaosAuthorizationUserService userService = effectiveBeanFactory == null
                ? null
                : effectiveBeanFactory.getBeanProvider(ChaosAuthorizationUserService.class).getIfAvailable();
        RefreshTokenTombstoneStore tombstoneStore = effectiveBeanFactory == null
                ? null
                : effectiveBeanFactory.getBeanProvider(RefreshTokenTombstoneStore.class).getIfAvailable();
        AuthorizationRateLimiter authorizationRateLimiter = effectiveBeanFactory == null
                ? null
                : effectiveBeanFactory.getBeanProvider(AuthorizationRateLimiter.class).getIfAvailable();
        MfaLoginGate mfaLoginGate = effectiveBeanFactory == null
                ? null
                : effectiveBeanFactory.getBeanProvider(MfaLoginGate.class).getIfAvailable();
        AuthorizationEndpointPrincipalResolver principalResolver = effectiveBeanFactory == null
                ? null
                : effectiveBeanFactory.getBeanProvider(AuthorizationEndpointPrincipalResolver.class).getIfAvailable();
        OidcBackChannelLogoutService backChannelLogoutService = effectiveBeanFactory == null
                ? null
                : effectiveBeanFactory.getBeanProvider(OidcBackChannelLogoutService.class).getIfAvailable();
        List<OidcUserInfoClaimsCustomizer> userInfoCustomizers = effectiveBeanFactory == null
                ? List.of()
                : effectiveBeanFactory.getBeanProvider(OidcUserInfoClaimsCustomizer.class).orderedStream().toList();
        AuthorizationServerSettings endpoints = effectiveBeanFactory == null
                ? AuthorizationServerSettings.builder().build()
                : effectiveBeanFactory.getBeanProvider(AuthorizationServerSettings.class)
                        .getIfAvailable(() -> AuthorizationServerSettings.builder().build());
        ForwardedClientIpResolver clientIpResolver = loginClientIpResolver(properties, environment);
        List<String> userIpTrustedClients = properties.getRateLimit().getUserIpTrustedClients();
        ChaosGrantAuthenticationProvider grantProvider = new ChaosGrantAuthenticationProvider(
                handlers,
                authorizationService,
                tokenGenerator,
                kickoutService,
                sessionRegistry,
                auditEventPublisher,
                authorizationRateLimiter,
                mfaLoginGate
        );
        grantProvider.setUserIpTrustedClients(userIpTrustedClients);
        ChaosAuthorizationCodeAuthenticationProvider authorizationCodeProvider =
                new ChaosAuthorizationCodeAuthenticationProvider(
                        authorizationService, tokenGenerator, kickoutService, sessionRegistry, auditEventPublisher);
        authorizationCodeProvider.setKickoutEnabled(properties.getAuthorizationCode().isKickoutEnabled());
        authorizationCodeProvider.setUserIpTrustedClients(userIpTrustedClients);
        String introspectionScope = properties.getIntrospection().getRequiredScope();
        boolean userInfoEnabled = properties.getOidc().isUserInfoEnabled();
        OAuth2AuthorizationServerConfigurer authorizationServerConfigurer =
                new OAuth2AuthorizationServerConfigurer();
        http.securityMatcher(authorizationServerConfigurer.getEndpointsMatcher())
                .with(authorizationServerConfigurer, authorizationServer -> authorizationServer
                        .authorizationEndpoint(authorizationEndpoint -> {
                            if (StringUtils.hasText(properties.getConsentPage())) {
                                authorizationEndpoint.consentPage(properties.getConsentPage());
                            }
                            if (principalResolver != null) {
                                // 授权码签发后把统一登录会话写到授权对象上，id_token 的 sid / auth_time 由此而来
                                authorizationEndpoint.authenticationProviders(providers -> providers.replaceAll(
                                        provider -> provider instanceof OAuth2AuthorizationCodeRequestAuthenticationProvider
                                                || provider instanceof OAuth2AuthorizationConsentAuthenticationProvider
                                                ? new AuthorizationEndpointSessionBindingProvider(
                                                        provider, authorizationService)
                                                : provider));
                            }
                        })
                        .tokenIntrospectionEndpoint(introspectionEndpoint -> {
                            if (StringUtils.hasText(introspectionScope)) {
                                // 必须替换而不是追加：某个 Provider 拒绝后 Spring 会继续尝试下一个
                                introspectionEndpoint
                                        .authenticationProviders(providers -> providers.replaceAll(
                                                provider -> provider instanceof OAuth2TokenIntrospectionAuthenticationProvider
                                                        ? new ScopeRestrictedIntrospectionAuthenticationProvider(
                                                                provider, introspectionScope)
                                                        : provider))
                                        .errorResponseHandler(new IntrospectionErrorResponseHandler());
                            }
                        })
                        .tokenEndpoint(tokenEndpoint -> tokenEndpoint
                                .accessTokenRequestConverter(new ChaosGrantAuthenticationConverter(
                                        handlers, clientIpResolver))
                                .accessTokenRequestConverter(
                                        new ChaosAuthorizationCodeAuthenticationConverter(clientIpResolver))
                                .authenticationProvider(grantProvider)
                                .authenticationProvider(authorizationCodeProvider)
                                .errorResponseHandler(new MfaTokenErrorResponseHandler(
                                        new RateLimitAwareTokenErrorResponseHandler(
                                                loginRetryAfterSeconds(properties))))
                                .authenticationProvider(new ChaosRefreshTokenAuthenticationProvider(
                                        authorizationService,
                                        tokenGenerator,
                                        sessionRegistry,
                                        jwtRevocationService,
                                        userService,
                                        tombstoneStore,
                                        auditEventPublisher,
                                        properties
                                ))
                                // 某个 Provider 拒绝后 Spring 会继续尝试下一个；保留默认实现会让已停用用户与重放的令牌刷新成功
                                .authenticationProviders(providers -> providers.removeIf(provider ->
                                        provider instanceof OAuth2RefreshTokenAuthenticationProvider
                                                || provider instanceof OAuth2AuthorizationCodeAuthenticationProvider))
                        )
                        .tokenRevocationEndpoint(revocationEndpoint -> revocationEndpoint
                                .authenticationProvider(new ChaosTokenRevocationAuthenticationProvider(
                                        authorizationService,
                                        sessionRegistry,
                                        jwtRevocationService,
                                        auditEventPublisher
                                ))
                        )
                        .oidc(oidc -> {
                            if (principalResolver != null || backChannelLogoutService != null) {
                                oidc.logoutEndpoint(logoutEndpoint -> logoutEndpoint.logoutResponseHandler(
                                        new OidcLogoutResponseHandler(principalResolver, backChannelLogoutService)));
                            }
                            if (userInfoEnabled) {
                                oidc.userInfoEndpoint(userInfoEndpoint -> userInfoEndpoint.userInfoMapper(
                                        new LoginUserInfoMapper(userInfoCustomizers)));
                            }
                            if (backChannelLogoutService != null) {
                                oidc.providerConfigurationEndpoint(configuration -> configuration
                                        .providerConfigurationCustomizer(builder -> builder
                                                .claim("backchannel_logout_supported", true)
                                                .claim("backchannel_logout_session_supported", true)));
                            }
                        }))
                .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated());
        if (principalResolver != null) {
            http.addFilterAfter(
                    new AuthorizationEndpointPrincipalFilter(
                            principalResolver, endpoints.getAuthorizationEndpoint(), endpoints.getOidcLogoutEndpoint()),
                    SecurityContextHolderFilter.class);
        }
        if (StringUtils.hasText(properties.getLoginPage())) {
            String authorizationEndpoint = endpoints.getAuthorizationEndpoint();
            http.exceptionHandling(exceptions -> exceptions.defaultAuthenticationEntryPointFor(
                    new LoginPageAuthenticationEntryPoint(
                            properties.getLoginPage(),
                            properties.getLoginPageReturnParameter(),
                            authorizationEndpoint,
                            new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)),
                    request -> "GET".equals(request.getMethod()) && authorizationEndpoint.equals(
                            request.getRequestURI().substring(request.getContextPath().length()))));
        }
        if (userInfoEnabled) {
            // 只在 /userinfo 上读取 Bearer 令牌，其余端点仍按客户端凭据认证
            http.oauth2ResourceServer(resourceServer -> resourceServer
                    .bearerTokenResolver(new UserInfoBearerTokenResolver(endpoints.getOidcUserInfoEndpoint()))
                    .opaqueToken(opaqueToken -> opaqueToken.introspector(
                            new LocalAccessTokenIntrospector(authorizationService))));
        }
        return http.build();
    }

    /**
     * 注册后端通道登出服务（{@code chaos.authorization.oidc.back-channel-logout.enabled=true}）。
     *
     * <p>OIDC 登出端点接受登出请求时由框架调用；统一登录会话因其他原因结束时由业务系统注入本 Bean 调用
     * {@link OidcBackChannelLogoutService#logoutSession}。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(
            prefix = "chaos.authorization.oidc.back-channel-logout", name = "enabled", havingValue = "true")
    public OidcBackChannelLogoutService oidcBackChannelLogoutService(
            OAuth2AuthorizationService authorizationService,
            AuthorizationSessionRegistry sessionRegistry,
            RegisteredClientRepository registeredClientRepository,
            JWKSource<SecurityContext> jwkSource,
            AuthorizationSessionOperations sessionOperations,
            ChaosAuthorizationProperties properties) {
        ChaosAuthorizationProperties.BackChannelLogout backChannelLogout =
                properties.getOidc().getBackChannelLogout();
        OidcBackChannelLogoutService service = new OidcBackChannelLogoutService(
                authorizationService,
                sessionRegistry,
                registeredClientRepository,
                new org.springframework.security.oauth2.jwt.NimbusJwtEncoder(signingKeySource(jwkSource)),
                properties.getIssuer(),
                backChannelLogout.getRequestTimeout(),
                backChannelLogout.getLogoutTokenTtl());
        service.setRevokeAuthorizations(sessionOperations, backChannelLogout.isRevokeAuthorizations());
        return service;
    }

    /**
     * 授权服务器非 OAuth2 协议端点的默认安全过滤器链（{@code @Order(2)}）。
     *
     * <p>防止注册 {@code @Order(1)} 协议过滤器链后抑制 Spring Boot 默认安全链，导致管理接口无认证暴露；
     * 同时动态读取并放行配置的图形验证码路径、退出登录路径（由 {@link ChaosLogoutController} 自行幂等解析 Bearer 头）、
     * 可选短信发码路径、基础健康探针端点以及 {@code chaos.authorization.permit-all-paths} 追加路径。</p>
     */
    @Bean
    @Order(2)
    @ConditionalOnMissingBean(name = {
            "defaultSecurityFilterChain",
            "chaosSecurityFilterChain",
            "authorizationServerDefaultSecurityFilterChain"
    })
    public SecurityFilterChain authorizationServerDefaultSecurityFilterChain(HttpSecurity http) throws Exception {
        ChaosAuthorizationProperties properties = resolveAuthorizationProperties(http);
        String[] permitAllPaths = resolveDefaultChainPermitPaths(properties);
        http.csrf(org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer::disable)
                .httpBasic(org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(
                        org.springframework.security.config.http.SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(permitAllPaths).permitAll()
                        .anyRequest().authenticated());
        return http.build();
    }

    static String[] resolveDefaultChainPermitPaths(ChaosAuthorizationProperties properties) {
        ChaosAuthorizationProperties effective = properties == null ? new ChaosAuthorizationProperties() : properties;
        List<String> paths = new ArrayList<>(List.of(
                "/login",
                "/error",
                "/actuator/health/**"
        ));
        String loginPage = effective.getLoginPage();
        if (loginPage != null && loginPage.startsWith("/") && !loginPage.startsWith("//")) {
            // 统一登录页在本站时必须能匿名访问，否则未登录的浏览器会在登录页与授权端点之间来回跳转
            int query = loginPage.indexOf('?');
            paths.add(query < 0 ? loginPage : loginPage.substring(0, query));
        }
        for (String extra : effective.getPermitAllPaths()) {
            if (extra != null && !extra.isBlank()) {
                paths.add(normalizePermitPath(extra, extra));
            }
        }
        String captchaPath = normalizePermitPath(effective.getCaptcha().getPath(), "/api/v1/auth/captcha");
        paths.add(captchaPath);
        if (!captchaPath.endsWith("/**")) {
            paths.add(captchaPath.endsWith("/") ? captchaPath + "**" : captchaPath + "/**");
        }
        if (effective.getLogout().isEnabled()) {
            paths.add(normalizePermitPath(effective.getLogout().getPath(), "/api/v1/auth/logout"));
        }
        if (effective.getSms().isSendEndpointEnabled()) {
            paths.add(normalizePermitPath(effective.getSms().getSendPath(), "/api/v1/auth/sms/send"));
        }
        if (effective.getGrant().isDefaultEmailEnabled()) {
            paths.add(normalizePermitPath(effective.getEmail().getSendPath(), "/api/v1/auth/email/send"));
        }
        return paths.stream().distinct().toArray(String[]::new);
    }

    private static String normalizePermitPath(String configured, String defaultPath) {
        if (configured == null || configured.isBlank()) {
            return defaultPath;
        }
        String trimmed = configured.trim();
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    /**
     * 登录 IP 解析器：使用 {@code chaos.web.forwarding.trusted-proxies}，未配置时不信任任何代理。
     */
    static ForwardedClientIpResolver loginClientIpResolver(
            ChaosAuthorizationProperties properties,
            Environment environment) {
        List<String> trustedProxies = environment == null
                ? List.of()
                : Binder.get(environment)
                        .bind("chaos.web.forwarding.trusted-proxies", Bindable.listOf(String.class))
                        .orElse(List.of());
        return new ForwardedClientIpResolver(trustedProxies);
    }

    /**
     * 登录配额超限时 429 响应的 {@code Retry-After}：取按 IP 登录配额的统计窗口（秒）。
     */
    static long loginRetryAfterSeconds(ChaosAuthorizationProperties properties) {
        RateQuota perIp = properties.getRateLimit().getLogin().getPerIp();
        return perIp.getWindow() == null ? 60L : Math.max(1L, perIp.getWindow().toSeconds());
    }

    /**
     * 注册认证端点配额守卫（短信发码、password / sms_code 登录、图形验证码创建）。
     *
     * <p>限流后端选择顺序：容器中唯一的非内存 {@link RateLimiter} Bean（例如 chaos-redis-starter 注册的 Redisson 集群限流）
     * → 存在 StringRedisTemplate 时基于它的 Redis 滑动窗口限流 → 单实例内存限流（生产模式下由
     * {@link AuthorizationProductionSafetyChecker} 告警）。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.rate-limit", name = "enabled", havingValue = "true", matchIfMissing = true)
    public AuthorizationRateLimiter authorizationRateLimiter(
            ChaosAuthorizationProperties properties,
            ObjectProvider<RateLimiter> rateLimiterProvider,
            BeanFactory beanFactory) {
        ChaosAuthorizationProperties.RateLimit rateLimit = properties.getRateLimit();
        RateLimiter rateLimiter = rateLimiterProvider.getIfUnique();
        if ((rateLimiter == null || rateLimiter instanceof InMemoryRateLimiter)
                && REDIS_PRESENT && AuthorizationRedisStores.hasStringRedisTemplate(beanFactory)) {
            rateLimiter = AuthorizationRedisStores.rateLimiter(beanFactory, rateLimit);
        }
        if (rateLimiter == null) {
            LOGGER.info("未检测到 RateLimiter Bean 或 StringRedisTemplate，认证端点配额使用本地内存计数，多实例部署时各实例独立计数");
            rateLimiter = new InMemoryRateLimiter(rateLimit.getMaxLocalKeys());
        }
        return new AuthorizationRateLimiter(rateLimiter, rateLimit);
    }

    private BeanFactory resolveBeanFactory(HttpSecurity http) {
        if (http != null) {
            ApplicationContext context = http.getSharedObject(ApplicationContext.class);
            if (context != null) {
                return context;
            }
        }
        return autowiredBeanFactory;
    }

    private ChaosAuthorizationProperties resolveAuthorizationProperties(HttpSecurity http) {
        BeanFactory effectiveBeanFactory = resolveBeanFactory(http);
        if (effectiveBeanFactory != null) {
            ChaosAuthorizationProperties bound = effectiveBeanFactory
                    .getBeanProvider(ChaosAuthorizationProperties.class)
                    .getIfAvailable();
            if (bound != null) {
                return bound;
            }
        }
        return new ChaosAuthorizationProperties();
    }

    /**
     * 授权服务器即使不引入 chaos-redis-starter，也必须使用统一的 Redis key/value 序列化策略。
     */
    @Bean(name = "chaosAuthorizationRedisTemplateSerializationPostProcessor")
    @ConditionalOnClass(name = "org.springframework.data.redis.core.RedisTemplate")
    @ConditionalOnMissingBean(name = "chaosAuthorizationRedisTemplateSerializationPostProcessor")
    public static BeanPostProcessor chaosRedisTemplateSerializationPostProcessor(Environment environment) {
        // 必须带上 Environment：两个后置处理器谁先执行不确定，这里不读 chaos.redis.serializer.allowed-packages
        // 的话，先执行时业务登记的白名单包会失效。
        return RedisSerializationSupport.postProcessor(environment);
    }

    /**
     * 注册用户服务，业务系统未提供实现时拒绝所有登录。
     */
    @Bean
    @ConditionalOnMissingBean
    public ChaosAuthorizationUserService chaosAuthorizationUserService() {
        return new RejectingChaosAuthorizationUserService();
    }

    /**
     * 注册框架统一退出登录端点。
     *
     * <p>业务系统无需各自实现 logout;可通过 {@code chaos.authorization.logout.enabled=false}
     * 关闭，或 {@code chaos.authorization.logout.path} 调整路径。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.logout", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ChaosLogoutController chaosLogoutController(
            OAuth2AuthorizationService authorizationService,
            AuthorizationSessionRegistry sessionRegistry,
            JwtRevocationService jwtRevocationService,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider) {
        return new ChaosLogoutController(
                authorizationService,
                sessionRegistry,
                new AuthorizationTokenRevoker(jwtRevocationService),
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new)
        );
    }

    /**
     * 注册生产安全检查器，提示授权服务器仍在使用不安全的开发实现。
     */
    @Bean
    @ConditionalOnMissingBean
    public AuthorizationProductionSafetyChecker authorizationProductionSafetyChecker(
            ChaosAuthorizationProperties properties,
            Environment environment,
            ObjectProvider<RegisteredClientRepository> registeredClientRepositoryProvider,
            ObjectProvider<OAuth2AuthorizationService> authorizationServiceProvider,
            ObjectProvider<OAuth2AuthorizationConsentService> authorizationConsentServiceProvider,
            ObjectProvider<AuthorizationSessionRegistry> sessionRegistryProvider,
            ObjectProvider<AuthorizationKickoutService> kickoutServiceProvider,
            ObjectProvider<JwtRevocationService> jwtRevocationServiceProvider,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
            ObjectProvider<AuthorizationRateLimiter> authorizationRateLimiterProvider) {
        return new AuthorizationProductionSafetyChecker(
                properties,
                environment,
                registeredClientRepositoryProvider.getIfAvailable(),
                authorizationServiceProvider.getIfAvailable(),
                authorizationConsentServiceProvider.getIfAvailable(),
                sessionRegistryProvider.getIfAvailable(),
                kickoutServiceProvider.getIfAvailable(),
                jwtRevocationServiceProvider.getIfAvailable(),
                auditEventPublisherProvider.getIfAvailable(),
                authorizationRateLimiterProvider.getIfAvailable()
        );
    }

    /**
     * 注册短信验证码存储（存在 {@code StringRedisTemplate} 时优先使用 Redis 共享存储，否则回退本地内存存储）。
     */
    @Bean
    @ConditionalOnMissingBean
    public SmsCodeStore smsCodeStore(ChaosAuthorizationProperties properties, BeanFactory beanFactory) {
        if (REDIS_PRESENT && AuthorizationRedisStores.hasStringRedisTemplate(beanFactory)) {
            return AuthorizationRedisStores.smsCodeStore(beanFactory, properties);
        }
        return new InMemorySmsCodeStore(properties.getSms().getMaxLocalEntries());
    }

    /**
     * 注册默认短信验证码服务（与 password 一样始终注册，哪个客户端能用 {@code sms_code} 由客户端的 grant-types 决定）。
     *
     * <p>短信实际在用时（配置的客户端声明了 {@code sms_code}、开启了发码接口或注册了 {@link SmsSender}），
     * 生产模式下拒绝本地内存存储。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public SmsCodeVerifier smsCodeVerifier(
            ChaosAuthorizationProperties properties,
            SmsCodeStore smsCodeStore,
            ObjectProvider<SmsSender> smsSenderProvider,
            ObjectProvider<CaptchaService> captchaServiceProvider,
            ObjectProvider<AuthorizationRateLimiter> authorizationRateLimiterProvider,
            Environment environment) {
        SmsSender smsSender = smsSenderProvider.getIfAvailable();
        if (smsInUse(properties, smsSender != null)) {
            rejectInMemoryCodeStoreInProduction(smsCodeStore, InMemorySmsCodeStore.class, "短信", "RedisSmsCodeStore",
                    environment);
        }
        return smsCodeService(properties, smsCodeStore, smsSender, captchaServiceProvider, authorizationRateLimiterProvider);
    }

    /**
     * 注册可选的短信验证码发送 HTTP 接口：要求有 {@link SmsSender}；{@code require-captcha=true} 时要求开启图形验证码。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.sms", name = "send-endpoint-enabled", havingValue = "true")
    public SmsCodeController smsCodeController(
            SmsCodeVerifier smsCodeVerifier,
            SmsCodeStore smsCodeStore,
            ChaosAuthorizationProperties properties,
            ObjectProvider<SmsSender> smsSenderProvider,
            ObjectProvider<CaptchaService> captchaServiceProvider,
            ObjectProvider<AuthorizationRateLimiter> authorizationRateLimiterProvider,
            SendCodeClientAuthenticator sendCodeClientAuthenticator,
            Environment environment) {
        SmsSender smsSender = smsSenderProvider.getIfAvailable();
        if (smsSender == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "短信验证码发送接口已开启，但没有可用的 SmsSender",
                    "chaos.authorization.sms.send-endpoint-enabled=true，而容器中没有 com.chaos.authorization.sms.SmsSender Bean",
                    "注册 SmsSender Bean 对接短信服务商，或关闭 chaos.authorization.sms.send-endpoint-enabled"));
        }
        requireCaptchaForSendEndpoint(
                sendCaptchaNeeded(properties, ChaosAuthorizationGrantTypes.SMS_CODE.getValue(),
                        properties.getSms().isRequireCaptcha()),
                captchaServiceProvider, "sms");
        ForwardedClientIpResolver clientIpResolver = loginClientIpResolver(properties, environment);
        boolean allowAnonymousSend = properties.getSms().isAllowAnonymousSend();
        if (smsCodeVerifier instanceof DefaultSmsCodeService service) {
            return new SmsCodeController(service, clientIpResolver, sendCodeClientAuthenticator, allowAnonymousSend);
        }
        rejectInMemoryCodeStoreInProduction(smsCodeStore, InMemorySmsCodeStore.class, "短信", "RedisSmsCodeStore",
                environment);
        return new SmsCodeController(smsCodeService(properties, smsCodeStore, smsSender, captchaServiceProvider,
                authorizationRateLimiterProvider), clientIpResolver, sendCodeClientAuthenticator, allowAnonymousSend);
    }

    private static DefaultSmsCodeService smsCodeService(
            ChaosAuthorizationProperties properties,
            SmsCodeStore smsCodeStore,
            SmsSender smsSender,
            ObjectProvider<CaptchaService> captchaServiceProvider,
            ObjectProvider<AuthorizationRateLimiter> authorizationRateLimiterProvider) {
        ChaosAuthorizationProperties.Sms sms = properties.getSms();
        return new DefaultSmsCodeService(
                smsCodeStore,
                smsSender,
                captchaServiceProvider.getIfAvailable(),
                sms.getCodeLength(),
                sms.getTtl(),
                sms.getSendCooldown(),
                sms.isRequireCaptcha(),
                authorizationRateLimiterProvider.getIfAvailable()
        );
    }

    /**
     * 短信验证码是否实际在用：启用 sms_code 且配置的客户端声明了它、开启了发码接口，或业务注册了 {@link SmsSender}。
     */
    static boolean smsInUse(ChaosAuthorizationProperties properties, boolean smsSenderPresent) {
        return (properties.getGrant().isDefaultSmsEnabled()
                && AuthorizationRegisteredClients.anyConfiguredClientDeclares(properties, "sms_code"))
                || properties.getSms().isSendEndpointEnabled()
                || smsSenderPresent;
    }

    /**
     * 邮箱验证码是否实际在用：启用 email_code 且配置的客户端声明了它，或开启了发码接口。
     *
     * <p>不把 {@link EmailSender} 算在内：配置了 {@code spring.mail.*}（例如用于业务通知）时框架会自动注册 SMTP 投递，
     * 但这不代表使用了邮箱登录。</p>
     */
    static boolean emailInUse(ChaosAuthorizationProperties properties) {
        return properties.getGrant().isDefaultEmailEnabled()
                && AuthorizationRegisteredClients.anyConfiguredClientDeclares(properties, "email_code");
    }

    /**
     * 验证码实际在用时，生产模式下不允许使用本地内存存储：多实例间验证码、重发冷却与失败次数不共享，
     * 换一个实例即可绕过冷却并重复猜码。放行名称为内存存储类名的 kebab-case（如 {@code in-memory-sms-code-store}）。
     */
    private static void rejectInMemoryCodeStoreInProduction(
            Object store, Class<?> inMemoryType, String channel, String redisStore, Environment environment) {
        if (!inMemoryType.isInstance(store)
                || environment == null
                || !ProductionSafety.isProductionEnvironment(environment)
                || ProductionSafety.isAllowed(environment, ProductionSafety.unsafeDefaultName(inMemoryType))) {
            return;
        }
        ProductionSafety.report(environment, List.of(ProductionSafety.withAllowName(
                "chaos-authorization: 生产环境" + channel + "验证码不能使用 " + inMemoryType.getSimpleName()
                        + "，多实例间验证码与重发冷却不共享，请引入 chaos-redis-starter（使用 " + redisStore + "）",
                inMemoryType)));
    }

    /**
     * 发码接口要求图形验证码而没有 {@link CaptchaService} 时启动失败：否则每次发码都返回 invalid_captcha。
     */
    private static void requireCaptchaForSendEndpoint(
            boolean requireCaptcha, ObjectProvider<CaptchaService> captchaServiceProvider, String channel) {
        if (requireCaptcha && captchaServiceProvider.getIfAvailable() == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    channel + " 验证码发送接口要求图形验证码，但没有可用的 CaptchaService",
                    "chaos.authorization." + channel + ".require-captcha=true，而 chaos.authorization.captcha.enabled 未开启",
                    "设置 chaos.authorization.captcha.enabled=true 并引入 chaos-redis-starter；"
                            + "确有其他人机校验时才设置 chaos.authorization." + channel + ".require-captcha=false"));
        }
    }

    /**
     * 注册邮箱验证码存储：存在 {@code StringRedisTemplate} 时使用 Redis 共享存储，否则使用本地内存存储。
     */
    @Bean
    @ConditionalOnMissingBean
    public EmailCodeStore emailCodeStore(ChaosAuthorizationProperties properties, BeanFactory beanFactory) {
        if (REDIS_PRESENT && AuthorizationRedisStores.hasStringRedisTemplate(beanFactory)) {
            return AuthorizationRedisStores.emailCodeStore(beanFactory, properties);
        }
        return new InMemoryEmailCodeStore(properties.getEmail().getMaxLocalEntries());
    }

    /**
     * 注册邮箱验证码服务（与 password 一样始终注册，哪个客户端能用 {@code email_code} 由客户端的 grant-types 决定）。
     *
     * <p>邮箱验证码实际在用时（配置的客户端声明了 {@code email_code} 或开启了发码接口），生产模式下拒绝本地内存存储。</p>
     */
    @Bean
    @ConditionalOnMissingBean(EmailCodeVerifier.class)
    public DefaultEmailCodeService emailCodeService(
            ChaosAuthorizationProperties properties,
            EmailCodeStore emailCodeStore,
            ObjectProvider<EmailSender> emailSenderProvider,
            ObjectProvider<CaptchaService> captchaServiceProvider,
            ObjectProvider<AuthorizationRateLimiter> authorizationRateLimiterProvider,
            Environment environment) {
        if (emailInUse(properties)) {
            rejectInMemoryCodeStoreInProduction(emailCodeStore, InMemoryEmailCodeStore.class, "邮箱",
                    "RedisEmailCodeStore", environment);
        }
        ChaosAuthorizationProperties.Email email = properties.getEmail();
        return new DefaultEmailCodeService(
                emailCodeStore,
                emailSenderProvider.getIfAvailable(),
                captchaServiceProvider.getIfAvailable(),
                email.getCodeLength(),
                email.getTtl(),
                email.getSendCooldown(),
                email.isRequireCaptcha(),
                authorizationRateLimiterProvider.getIfAvailable()
        );
    }

    /**
     * 注册邮箱验证码发送接口：与 email_code 登录一起默认注册，接口本身要求客户端认证且客户端声明了 email_code，
     * 没有客户端声明时无人能调用。配置的客户端声明了 email_code 时检查：必须有 {@link EmailSender}；
     * 需要图形验证码（全局或任一客户端 require-captcha=true）时必须开启图形验证码。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(DefaultEmailCodeService.class)
    @ConditionalOnProperty(prefix = "chaos.authorization.grant", name = "default-email-enabled", havingValue = "true",
            matchIfMissing = true)
    public EmailCodeController emailCodeController(
            DefaultEmailCodeService emailCodeService,
            ChaosAuthorizationProperties properties,
            ObjectProvider<EmailSender> emailSenderProvider,
            ObjectProvider<CaptchaService> captchaServiceProvider,
            SendCodeClientAuthenticator sendCodeClientAuthenticator,
            Environment environment) {
        if (emailInUse(properties)) {
            if (emailSenderProvider.getIfAvailable() == null) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "有客户端声明了 email_code，但没有可用的 EmailSender，验证码邮件发不出去",
                        "chaos.authorization.client.registrations.*.grant-types 含 email_code，而容器中既没有 Spring MailSender "
                                + "也没有自定义 EmailSender",
                        "引入 spring-boot-starter-mail 并配置 spring.mail.host / username / password（密码用环境变量注入），"
                                + "或注册自己的 com.chaos.authorization.email.EmailSender Bean"));
            }
            requireCaptchaForSendEndpoint(
                    sendCaptchaNeeded(properties, ChaosAuthorizationGrantTypes.EMAIL_CODE.getValue(),
                            properties.getEmail().isRequireCaptcha()),
                    captchaServiceProvider, "email");
        }
        return new EmailCodeController(
                emailCodeService, loginClientIpResolver(properties, environment), sendCodeClientAuthenticator);
    }

    /**
     * 发码接口的客户端认证器：与令牌端点一样校验客户端密钥。容器中有 {@link PasswordEncoder} Bean 时使用它
     * （与 Spring Authorization Server 的规则一致），否则使用 {@code DelegatingPasswordEncoder}（支持 {@code {bcrypt}} 等前缀）。
     */
    @Bean
    @ConditionalOnMissingBean
    public SendCodeClientAuthenticator sendCodeClientAuthenticator(
            RegisteredClientRepository registeredClientRepository,
            ObjectProvider<PasswordEncoder> passwordEncoderProvider) {
        return new SendCodeClientAuthenticator(registeredClientRepository,
                passwordEncoderProvider.getIfAvailable(PasswordEncoderFactories::createDelegatingPasswordEncoder));
    }

    /**
     * 发码接口是否需要图形验证码：配置文件里声明了该授权类型的客户端中，只要有一个（按客户端覆盖值或全局值）要求图形验证码就需要；
     * 没有客户端声明时按全局值判断（客户端可能是运行期动态注册的）。
     */
    static boolean sendCaptchaNeeded(ChaosAuthorizationProperties properties, String grantType, boolean globalRequired) {
        List<ChaosAuthorizationProperties.ClientRegistration> declaring =
                properties.getClient().getRegistrations().values().stream()
                        .filter(registration -> Arrays.stream(registration.getGrantTypes())
                                .anyMatch(declared -> declared != null && grantType.equals(declared.trim())))
                        .toList();
        if (declaring.isEmpty()) {
            return globalRequired;
        }
        return declaring.stream().anyMatch(registration -> {
            Boolean override = ChaosAuthorizationGrantTypes.EMAIL_CODE.getValue().equals(grantType)
                    ? registration.getEmail().getRequireCaptcha()
                    : registration.getSms().getRequireCaptcha();
            return override == null ? globalRequired : override;
        });
    }

    /**
     * 注册邮箱验证码登录处理器（{@code grant_type=email_code}），与 password 一样默认注册，客户端在 grant-types
     * 中声明 {@code email_code} 后才能使用。
     *
     * <p>配置的客户端声明了 {@code email_code} 而 {@link ChaosAuthorizationUserService} 没有实现 {@code loadByEmail} 时启动失败。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.grant", name = "default-email-enabled", havingValue = "true",
            matchIfMissing = true)
    public EmailCodeGrantAuthenticationHandler emailCodeGrantAuthenticationHandler(
            ChaosAuthorizationUserService userService,
            EmailCodeVerifier emailCodeVerifier,
            ChaosAuthorizationProperties properties,
            ObjectProvider<LoginFailureLimiter> loginFailureLimiterProvider) {
        if (AuthorizationRegisteredClients.anyConfiguredClientDeclares(properties, "email_code")
                && !overridesLoadByEmail(userService)) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "客户端声明了 email_code，但 ChaosAuthorizationUserService 没有实现 loadByEmail",
                    ClassUtils.getUserClass(userService).getName() + " 使用了 loadByEmail 的默认实现（不支持邮箱登录）",
                    "在 ChaosAuthorizationUserService 实现中覆盖 loadByEmail(tenant, email)，"
                            + "或从 chaos.authorization.client.registrations.*.grant-types 中去掉 email_code"));
        }
        return new EmailCodeGrantAuthenticationHandler(
                userService, emailCodeVerifier, loginFailureLimiterProvider.getIfAvailable());
    }

    private static boolean overridesLoadByEmail(ChaosAuthorizationUserService userService) {
        try {
            return ClassUtils.getUserClass(userService)
                    .getMethod("loadByEmail", String.class, String.class)
                    .getDeclaringClass() != ChaosAuthorizationUserService.class;
        } catch (NoSuchMethodException ex) {
            return false;
        }
    }

    /**
     * 注册默认用户名密码登录处理器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.grant", name = "default-password-enabled", havingValue = "true", matchIfMissing = true)
    public PasswordGrantAuthenticationHandler passwordGrantAuthenticationHandler(
            ChaosAuthorizationUserService userService,
            ObjectProvider<CaptchaService> captchaServiceProvider,
            ObjectProvider<LoginFailureLimiter> loginFailureLimiterProvider,
            ChaosAuthorizationProperties properties) {
        return new PasswordGrantAuthenticationHandler(
                userService,
                captchaServiceProvider.getIfAvailable(),
                loginFailureLimiterProvider.getIfAvailable(),
                properties.getLoginLock().isGlobalAccountLockEnabled()
        );
    }

    /**
     * 注册登录失败锁定限制器：存在 StringRedisTemplate 时使用 Redis 共享计数，否则使用单实例内存计数。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.login-lock", name = "enabled", havingValue = "true", matchIfMissing = true)
    public LoginFailureLimiter loginFailureLimiter(ChaosAuthorizationProperties properties, BeanFactory beanFactory) {
        ChaosAuthorizationProperties.LoginLock loginLock = properties.getLoginLock();
        if (REDIS_PRESENT && AuthorizationRedisStores.hasStringRedisTemplate(beanFactory)) {
            return AuthorizationRedisStores.loginFailureLimiter(beanFactory, loginLock);
        }
        LOGGER.info("未检测到 StringRedisTemplate，登录失败锁定使用本地内存计数，多实例部署时各实例独立计数");
        return new InMemoryLoginFailureLimiter(
                loginLock.getMaxFailures(),
                loginLock.getLockDuration(),
                loginLock.getMaxLocalEntries()
        );
    }

    /**
     * 注册 JDK AWT 图形验证码生成器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.captcha", name = "enabled", havingValue = "true")
    public CaptchaImageGenerator captchaImageGenerator(ChaosAuthorizationProperties properties) {
        ChaosAuthorizationProperties.Captcha captcha = properties.getCaptcha();
        return new AwtCaptchaImageGenerator(captcha.getLength(), captcha.getWidth(), captcha.getHeight());
    }

    /**
     * 注册 Redis 一次性验证码存储。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.captcha", name = "enabled", havingValue = "true")
    public CaptchaStore captchaStore(ChaosAuthorizationProperties properties, BeanFactory beanFactory) {
        requireRedis("Captcha");
        return AuthorizationRedisStores.captchaStore(beanFactory, properties);
    }

    /**
     * 注册默认图形验证码服务。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.captcha", name = "enabled", havingValue = "true")
    public CaptchaService captchaService(
            CaptchaImageGenerator imageGenerator,
            CaptchaStore captchaStore,
            ChaosAuthorizationProperties properties) {
        return new DefaultCaptchaService(imageGenerator, captchaStore, properties.getCaptcha().getTtl());
    }

    /**
     * 注册图形验证码公开端点。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.captcha", name = "enabled", havingValue = "true")
    public CaptchaController captchaController(
            CaptchaService captchaService,
            ChaosAuthorizationProperties properties,
            ObjectProvider<AuthorizationRateLimiter> authorizationRateLimiterProvider,
            Environment environment) {
        return new CaptchaController(
                captchaService,
                authorizationRateLimiterProvider.getIfAvailable(),
                loginClientIpResolver(properties, environment));
    }

    /**
     * 注册默认手机号验证码登录处理器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.grant", name = "default-sms-enabled", havingValue = "true", matchIfMissing = true)
    public SmsCodeGrantAuthenticationHandler smsCodeGrantAuthenticationHandler(
            ChaosAuthorizationUserService userService,
            SmsCodeVerifier smsCodeVerifier,
            ObjectProvider<LoginFailureLimiter> loginFailureLimiterProvider) {
        return new SmsCodeGrantAuthenticationHandler(
                userService, smsCodeVerifier, loginFailureLimiterProvider.getIfAvailable());
    }

    /**
     * 注册内存 OAuth2 客户端仓储，客户端完全由 registrations 配置驱动。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.client", name = "store-type", havingValue = "memory", matchIfMissing = true)
    public RegisteredClientRepository inMemoryRegisteredClientRepository(
            ChaosAuthorizationProperties properties) {
        return new InMemoryRegisteredClientRepository(
                AuthorizationRegisteredClients.configured(properties));
    }

    /**
     * 注册 Redis OAuth2 客户端仓储，并把 registrations 配置里的客户端写入 Redis。
     *
     * <p>写入是幂等的：主键由 clientId 确定性推导（{@link RegisteredClientIds}），
     * 每次启动落在同一条记录上，改了密钥或作用域也会原地覆盖，不会堆出多份客户端。</p>
     *
     * <p>token.type=redis 时应当配套使用本仓储：授权记录持久化而客户端注册信息留在内存里，
     * 会让每次重启都作废全部已签发令牌。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.client", name = "store-type", havingValue = "redis")
    public RegisteredClientRepository redisRegisteredClientRepository(
            ChaosAuthorizationProperties properties,
            BeanFactory beanFactory) {
        requireRedis("Redis client store mode");
        return AuthorizationRedisStores.registeredClientRepository(
                beanFactory,
                properties,
                AuthorizationRegisteredClients.configured(properties));
    }

    /**
     * 注册 JDBC OAuth2 客户端仓储。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.authorization.client", name = "store-type", havingValue = "jdbc")
    public RegisteredClientRepository jdbcRegisteredClientRepository(BeanFactory beanFactory) {
        requireJdbc("JDBC client store mode");
        return AuthorizationJdbcStores.registeredClientRepository(beanFactory);
    }

    /**
     * 根据 token 模式注册授权存储服务。
     */
    @Bean
    @ConditionalOnMissingBean
    public OAuth2AuthorizationService authorizationService(
            RegisteredClientRepository registeredClientRepository,
            ChaosAuthorizationProperties properties,
            BeanFactory beanFactory) {
        if (properties.getToken().getType() == ChaosAuthorizationProperties.TokenType.REDIS
                || properties.getClient().getStoreType() == ChaosAuthorizationProperties.ClientStoreType.REDIS) {
            requireRedis("Redis authorization store mode");
            return AuthorizationRedisStores.authorizationService(beanFactory, properties);
        }
        if (properties.getClient().getStoreType() == ChaosAuthorizationProperties.ClientStoreType.JDBC) {
            requireJdbc("JDBC authorization mode");
            return AuthorizationJdbcStores.authorizationService(beanFactory, registeredClientRepository);
        }
        return new org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService();
    }

    /**
     * 注册授权同意服务。
     */
    @Bean
    @ConditionalOnMissingBean
    public OAuth2AuthorizationConsentService authorizationConsentService(
            RegisteredClientRepository registeredClientRepository,
            ChaosAuthorizationProperties properties,
            BeanFactory beanFactory) {
        ChaosAuthorizationProperties.ConsentStoreType storeType = properties.getConsent().getStoreType();
        if (storeType == ChaosAuthorizationProperties.ConsentStoreType.AUTO) {
            storeType = (properties.getToken().getType() == ChaosAuthorizationProperties.TokenType.REDIS
                    || properties.getClient().getStoreType() == ChaosAuthorizationProperties.ClientStoreType.REDIS)
                    ? ChaosAuthorizationProperties.ConsentStoreType.REDIS
                    : properties.getClient().getStoreType() == ChaosAuthorizationProperties.ClientStoreType.JDBC
                            ? ChaosAuthorizationProperties.ConsentStoreType.JDBC
                            : ChaosAuthorizationProperties.ConsentStoreType.MEMORY;
        }
        if (storeType == ChaosAuthorizationProperties.ConsentStoreType.JDBC) {
            requireJdbc("JDBC authorization consent mode");
            return AuthorizationJdbcStores.authorizationConsentService(beanFactory, registeredClientRepository);
        }
        if (storeType == ChaosAuthorizationProperties.ConsentStoreType.REDIS) {
            requireRedis("Redis authorization consent mode");
            return AuthorizationRedisStores.authorizationConsentService(beanFactory, properties);
        }
        return new org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationConsentService();
    }

    /**
     * 注册 JWT 撤销服务。
     *
     * <p>与资源服务器、网关共用 chaos-security-redis 中唯一的 {@code RedisJwtRevocationService}：
     * 引入 chaos-redis-starter 时由 {@code ChaosSecurityRedisAutoConfiguration} 先行注册；授权服务器只引入
     * Spring Data Redis 时在这里用 {@code StringRedisTemplate} 注册同一实现。必须使用字符串序列化的模板，
     * {@code RedisTemplate<Object, Object>}（JDK 序列化 key）写入的黑名单对资源服务器不可见。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public JwtRevocationService authorizationJwtRevocationService(BeanFactory beanFactory) {
        if (REDIS_PRESENT && AuthorizationRedisStores.hasStringRedisTemplate(beanFactory)) {
            return AuthorizationRedisStores.jwtRevocationService(beanFactory);
        }
        return new NoopJwtRevocationService();
    }

    /**
     * 注册授权会话索引。
     */
    @Bean
    @ConditionalOnMissingBean
    public AuthorizationSessionRegistry authorizationSessionRegistry(
            ChaosAuthorizationProperties properties,
            BeanFactory beanFactory) {
        ChaosAuthorizationProperties.SessionRegistryType registryType =
                properties.getKickout().getSessionRegistryType();
        if (registryType == ChaosAuthorizationProperties.SessionRegistryType.REDIS) {
            requireRedis("Redis authorization session registry");
            return AuthorizationRedisStores.sessionRegistry(beanFactory, properties);
        }
        if (registryType == ChaosAuthorizationProperties.SessionRegistryType.AUTO
                && REDIS_PRESENT && AuthorizationRedisStores.hasObjectRedisTemplate(beanFactory)) {
            return AuthorizationRedisStores.sessionRegistry(beanFactory, properties);
        }
        return new InMemoryAuthorizationSessionRegistry(properties.getKickout().getMaxLocalSessions());
    }

    /**
     * 注册已轮换 refresh token 重放检测墓碑存储（存在 {@code StringRedisTemplate} 时优先使用 Redis 跨节点共享存储）。
     */
    @Bean
    @ConditionalOnMissingBean
    public RefreshTokenTombstoneStore refreshTokenTombstoneStore(
            ChaosAuthorizationProperties properties,
            BeanFactory beanFactory) {
        if (REDIS_PRESENT && AuthorizationRedisStores.hasStringRedisTemplate(beanFactory)) {
            return AuthorizationRedisStores.refreshTokenTombstoneStore(beanFactory, properties);
        }
        return new InMemoryRefreshTokenTombstoneStore(properties.getRefreshToken().getMaxLocalTombstones());
    }

    /**
     * 注册编程式授权会话查询与按用户/租户强制下线操作门面。
     */
    @Bean
    @ConditionalOnMissingBean
    public AuthorizationSessionOperations authorizationSessionOperations(
            OAuth2AuthorizationService authorizationService,
            AuthorizationSessionRegistry sessionRegistry,
            JwtRevocationService jwtRevocationService,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider) {
        return new AuthorizationSessionOperations(
                authorizationService,
                sessionRegistry,
                jwtRevocationService,
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new)
        );
    }

    /**
     * 邮箱验证码的 SMTP 投递：classpath 有 Spring 邮件支持且容器中有 {@link MailSender}
     * （spring-boot-starter-mail + {@code spring.mail.host}）时注册 {@link MailEmailSender}。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "org.springframework.mail.MailSender",
            "com.chaos.authorization.email.MailEmailSender"
    })
    static class EmailMailSenderConfiguration {

        @Bean
        @ConditionalOnBean(MailSender.class)
        @ConditionalOnMissingBean(EmailSender.class)
        EmailSender mailEmailSender(
                MailSender mailSender, ChaosAuthorizationProperties properties, Environment environment) {
            ChaosAuthorizationProperties.Email email = properties.getEmail();
            String from = StringUtils.hasText(email.getFrom()) ? email.getFrom() : environment.getProperty("spring.mail.username");
            return new MailEmailSender(mailSender, from, email.getSubject(), email.getTextTemplate());
        }
    }

    /**
     * 存在 Actuator 时可选暴露授权会话管理端点 {@code chaosAuthSessions}（默认关闭）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "org.springframework.boot.actuate.endpoint.annotation.Endpoint",
            "com.chaos.authorization.actuate.AuthorizationSessionsEndpoint"
    })
    @ConditionalOnProperty(prefix = "chaos.authorization.session-endpoint", name = "enabled", havingValue = "true")
    static class AuthorizationSessionsEndpointConfiguration {

        @Bean
        @ConditionalOnMissingBean
        AuthorizationSessionsEndpoint chaosAuthSessionsEndpoint(AuthorizationSessionOperations sessionOperations) {
            return new AuthorizationSessionsEndpoint(sessionOperations);
        }
    }

    /**
     * 注册互踢服务。
     */
    @Bean
    @ConditionalOnMissingBean
    public AuthorizationKickoutService authorizationKickoutService(
            OAuth2AuthorizationService authorizationService,
            AuthorizationSessionRegistry sessionRegistry,
            JwtRevocationService jwtRevocationService,
            ChaosAuthorizationProperties properties,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider) {
        AuditEventPublisher auditEventPublisher =
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new);
        if (!properties.getKickout().isEnabled()) {
            return new NoopAuthorizationKickoutService();
        }
        if (REDIS_PRESENT) {
            AuthorizationKickoutService redisKickoutService = AuthorizationRedisStores.kickoutService(
                    authorizationService, properties, jwtRevocationService, auditEventPublisher, sessionRegistry);
            if (redisKickoutService != null) {
                return redisKickoutService;
            }
        }
        return new IndexedAuthorizationKickoutService(
                authorizationService,
                sessionRegistry,
                jwtRevocationService,
                properties,
                auditEventPublisher
        );
    }

    /**
     * 注册授权服务器基础设置。
     */
    @Bean
    @ConditionalOnMissingBean
    public AuthorizationServerSettings authorizationServerSettings(ChaosAuthorizationProperties properties) {
        return AuthorizationServerSettings.builder().issuer(properties.getIssuer()).build();
    }

    /**
     * 注册 JWT claim 定制器。
     */
    @Bean
    @ConditionalOnMissingBean
    public ChaosTokenCustomizer chaosTokenCustomizer() {
        return new ChaosTokenCustomizer();
    }

    /**
     * 注册 OAuth2 token 生成器。
     */
    @Bean
    @ConditionalOnMissingBean
    public OAuth2TokenGenerator<?> tokenGenerator(
            JWKSource<SecurityContext> jwkSource,
            ChaosTokenCustomizer tokenCustomizer) {
        JwtGenerator jwtGenerator = new JwtGenerator(
                new org.springframework.security.oauth2.jwt.NimbusJwtEncoder(signingKeySource(jwkSource)));
        jwtGenerator.setJwtCustomizer(tokenCustomizer);
        OAuth2AccessTokenGenerator accessTokenGenerator = new OAuth2AccessTokenGenerator();
        accessTokenGenerator.setAccessTokenCustomizer(tokenCustomizer::customizeOpaque);
        OAuth2RefreshTokenGenerator refreshTokenGenerator = new OAuth2RefreshTokenGenerator();
        return new org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator(
                jwtGenerator,
                accessTokenGenerator,
                refreshTokenGenerator
        );
    }

    /**
     * 返回只包含私钥的签名密钥源。
     *
     * <p>JWKS 中可能包含轮换保留的旧公钥，签发时只允许使用带私钥的当前密钥，
     * 否则 Nimbus 编码器会因匹配到多把密钥而拒绝签名。</p>
     */
    static JWKSource<SecurityContext> signingKeySource(JWKSource<SecurityContext> jwkSource) {
        if (jwkSource instanceof SigningKeySource signingKeys) {
            // 两阶段轮换：已发布但未到启用时间的新密钥不参与签发。
            return signingKeys::getSigningKeys;
        }
        return (selector, context) -> jwkSource.get(selector, context)
                .stream()
                .filter(JWK::isPrivate)
                .toList();
    }

    /**
     * 注册 JWT 解码器。
     */
    @Bean
    @ConditionalOnMissingBean
    public JwtDecoder jwtDecoder(JWKSource<SecurityContext> jwkSource) {
        return OAuth2AuthorizationServerConfiguration.jwtDecoder(jwkSource);
    }

    /**
     * 注册默认 JWK 源（支持 {@code chaos.authorization.jwk.store-type=redis} 多实例共享与动态轮换）。
     */
    @Bean
    @ConditionalOnMissingBean
    public JWKSource<SecurityContext> jwkSource(ChaosAuthorizationProperties properties) {
        List<JWK> previousKeys = new ArrayList<>();
        // 旧公钥只参与 JWKS 发布和验签，保证密钥轮换期间在途 token 仍可被资源服务器校验。
        for (ChaosAuthorizationProperties.PreviousKey previousKey : properties.getJwk().getPreviousPublicKeys()) {
            previousKeys.add(loadPublicRsa(previousKey));
        }
        if (properties.usesRedisJwkStore()) {
            requireRedis("Redis JWK store mode");
            if (autowiredBeanFactory == null) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "授权服务器 Redis JWK 存储模式缺少 Spring BeanFactory",
                        "BeanFactory is required for Redis JWK store mode（已启用 chaos.authorization.jwk.store-type=redis）",
                        "通过 Spring 容器自动装配 JWKSource，或将 chaos.authorization.jwk.store-type 改为 local"));
            }
            return AuthorizationRedisStores.jwkSource(
                    autowiredBeanFactory,
                    properties,
                    () -> new JWKSet(loadOrGenerateRsa(properties.getJwk())),
                    previousKeys
            );
        }
        List<JWK> keys = new ArrayList<>();
        keys.add(loadOrGenerateRsa(properties.getJwk()));
        keys.addAll(previousKeys);
        return new ImmutableJWKSet<>(new JWKSet(keys));
    }

    /**
     * 优先加载配置的 RSA 密钥，未配置时生成临时 RSA JWK。
     */
    private RSAKey loadOrGenerateRsa(ChaosAuthorizationProperties.Jwk properties) {
        if (properties.getPublicKeyLocation() != null && properties.getPrivateKeyLocation() != null) {
            return loadRsa(properties);
        }
        return generateRsa(properties.getKeyId());
    }

    /**
     * 从 PEM 文件加载 RSA JWK。
     */
    private RSAKey loadRsa(ChaosAuthorizationProperties.Jwk properties) {
        try {
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            RSAPublicKey publicKey = (RSAPublicKey) keyFactory.generatePublic(new X509EncodedKeySpec(
                    readPem(properties.getPublicKeyLocation())));
            RSAPrivateKey privateKey = (RSAPrivateKey) keyFactory.generatePrivate(new PKCS8EncodedKeySpec(
                    readPem(properties.getPrivateKeyLocation())));
            return new RSAKey.Builder(publicKey)
                    .privateKey(privateKey)
                    .keyID(properties.getKeyId())
                    .build();
        } catch (Exception ex) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "加载授权服务器 RSA JWK 密钥失败",
                    "Failed to load RSA JWK（无法读取或解析 chaos.authorization.jwk.public-key-location / private-key-location）："
                            + ex.getMessage(),
                    "检查 chaos.authorization.jwk.public-key-location（X.509 PEM）与 "
                            + "chaos.authorization.jwk.private-key-location（PKCS#8 PEM）文件路径和密钥编码格式"), ex);
        }
    }

    /**
     * 从 PEM 文件加载仅含公钥的旧 RSA JWK。
     */
    private RSAKey loadPublicRsa(ChaosAuthorizationProperties.PreviousKey previousKey) {
        try {
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            RSAPublicKey publicKey = (RSAPublicKey) keyFactory.generatePublic(new X509EncodedKeySpec(
                    readPem(previousKey.getPublicKeyLocation())));
            return new RSAKey.Builder(publicKey)
                    .keyID(previousKey.getKeyId())
                    .build();
        } catch (Exception ex) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "加载授权服务器轮换旧 RSA 公钥失败：" + previousKey.getKeyId(),
                    "Failed to load previous RSA public key: " + previousKey.getKeyId() + " (" + ex.getMessage() + ")",
                    "检查 chaos.authorization.jwk.previous-public-keys 中对应 key-id 的 public-key-location 是否存在且为有效 X.509 PEM 公钥"),
                    ex);
        }
    }

    /**
     * 生成临时 RSA JWK。
     */
    private RSAKey generateRsa(String keyId) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keyPair = generator.generateKeyPair();
            return new RSAKey.Builder((RSAPublicKey) keyPair.getPublic())
                    .privateKey((RSAPrivateKey) keyPair.getPrivate())
                    .keyID(keyId == null || keyId.isBlank() ? UUID.randomUUID().toString() : keyId)
                    .build();
        } catch (Exception ex) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "生成授权服务器临时 RSA JWK 失败",
                    "Failed to generate RSA JWK: " + ex.getMessage(),
                    "检查运行环境 JCA RSA 安全提供者，或显式配置 chaos.authorization.jwk.public-key-location 与 private-key-location"),
                    ex);
        }
    }

    /**
     * 读取 PEM 文件并解码为 DER 字节。
     */
    private byte[] readPem(String location) throws Exception {
        String pem;
        if (location.startsWith("classpath:")) {
            String resourceName = location.substring("classpath:".length()).replaceFirst("^/", "");
            try (InputStream input = getClass().getClassLoader().getResourceAsStream(resourceName)) {
                if (input == null) {
                    throw new IllegalArgumentException("PEM resource not found: " + location);
                }
                pem = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
        } else {
            pem = Files.readString(Path.of(location));
        }
        String normalized = pem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(normalized);
    }
}
