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
import com.chaos.authorization.core.AuthorizationProductionSafetyChecker;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.core.RegisteredClientIds;
import com.chaos.authorization.core.RejectingChaosAuthorizationUserService;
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
import com.chaos.authorization.password.InMemoryLoginFailureLimiter;
import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.authorization.password.PasswordGrantAuthenticationHandler;
import com.chaos.authorization.ratelimit.AuthorizationRateLimiter;
import com.chaos.authorization.ratelimit.RateLimitAwareTokenErrorResponseHandler;
import com.chaos.authorization.ratelimit.RateQuota;
import com.chaos.authorization.sms.DefaultSmsCodeService;
import com.chaos.authorization.sms.InMemorySmsCodeStore;
import com.chaos.authorization.sms.RejectingSmsCodeVerifier;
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
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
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

/**
 * Authorization starter 自动装配。
 *
 * <p>显式声明先于资源服务器安全自动装配和 Spring Boot 默认安全/授权服务器自动装配执行，
 * 保证授权服务器端点过滤器链（{@code @Order(1)}）稳定优先注册，而不是依赖自动装配类名的字母顺序。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(beforeName = {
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
        OAuth2AuthorizationServerConfigurer authorizationServerConfigurer =
                new OAuth2AuthorizationServerConfigurer();
        http.securityMatcher(authorizationServerConfigurer.getEndpointsMatcher())
                .with(authorizationServerConfigurer, authorizationServer -> authorizationServer
                        .tokenEndpoint(tokenEndpoint -> tokenEndpoint
                                .accessTokenRequestConverter(new ChaosGrantAuthenticationConverter(
                                        handlers, loginClientIpResolver(properties, environment)))
                                .authenticationProvider(new ChaosGrantAuthenticationProvider(
                                        handlers,
                                        authorizationService,
                                        tokenGenerator,
                                        kickoutService,
                                        sessionRegistry,
                                        auditEventPublisher,
                                        authorizationRateLimiter
                                ))
                                .errorResponseHandler(new RateLimitAwareTokenErrorResponseHandler(
                                        loginRetryAfterSeconds(properties)))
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
                        )
                        .tokenRevocationEndpoint(revocationEndpoint -> revocationEndpoint
                                .authenticationProvider(new ChaosTokenRevocationAuthenticationProvider(
                                        authorizationService,
                                        sessionRegistry,
                                        jwtRevocationService,
                                        auditEventPublisher
                                ))
                        )
                        .oidc(Customizer.withDefaults()))
                .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated());
        return http.build();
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
    public static BeanPostProcessor chaosRedisTemplateSerializationPostProcessor() {
        return RedisSerializationSupport.postProcessor();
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
     * 注册默认短信验证码校验器：当开启 {@code chaos.authorization.sms.enabled}、开启内置发码接口或注入 {@link SmsSender}
     * 时自动启用 {@link DefaultSmsCodeService}；否则拒绝所有验证码。
     */
    @Bean
    @ConditionalOnMissingBean
    public SmsCodeVerifier smsCodeVerifier(
            ChaosAuthorizationProperties properties,
            SmsCodeStore smsCodeStore,
            ObjectProvider<SmsSender> smsSenderProvider,
            ObjectProvider<CaptchaService> captchaServiceProvider,
            ObjectProvider<AuthorizationRateLimiter> authorizationRateLimiterProvider) {
        ChaosAuthorizationProperties.Sms sms = properties.getSms();
        SmsSender smsSender = smsSenderProvider.getIfAvailable();
        if (sms.isEnabled() || sms.isSendEndpointEnabled() || smsSender != null) {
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
        return new RejectingSmsCodeVerifier();
    }

    /**
     * 注册可选的短信验证码发送 HTTP 接口。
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
            Environment environment) {
        ForwardedClientIpResolver clientIpResolver = loginClientIpResolver(properties, environment);
        if (smsCodeVerifier instanceof DefaultSmsCodeService service) {
            return new SmsCodeController(service, clientIpResolver);
        }
        ChaosAuthorizationProperties.Sms sms = properties.getSms();
        return new SmsCodeController(new DefaultSmsCodeService(
                smsCodeStore,
                smsSenderProvider.getIfAvailable(),
                captchaServiceProvider.getIfAvailable(),
                sms.getCodeLength(),
                sms.getTtl(),
                sms.getSendCooldown(),
                sms.isRequireCaptcha(),
                authorizationRateLimiterProvider.getIfAvailable()
        ), clientIpResolver);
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
            ObjectProvider<LoginFailureLimiter> loginFailureLimiterProvider) {
        return new PasswordGrantAuthenticationHandler(
                userService,
                captchaServiceProvider.getIfAvailable(),
                loginFailureLimiterProvider.getIfAvailable()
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
                    authorizationService, properties, jwtRevocationService, auditEventPublisher);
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
