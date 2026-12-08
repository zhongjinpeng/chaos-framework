package com.chaos.autoconfigure.gateway;

import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.autoconfigure.support.ProductionSafetyEnforcer;
import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.autoconfigure.security.ChaosResourceServerProperties;
import com.chaos.autoconfigure.tenant.ChaosTenantAutoConfiguration;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.core.resilience.ResilienceRegistry;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.gateway.filter.AccessControlGatewayFilter;
import com.chaos.gateway.filter.BlacklistFilter;
import com.chaos.gateway.filter.GatewayAccessLogFilter;
import com.chaos.gateway.filter.GatewayDownstreamTimingFilter;
import com.chaos.gateway.filter.GatewayFallbackExceptionHandler;
import com.chaos.gateway.filter.GatewayIdentityMdcFilter;
import com.chaos.gateway.filter.GatewayRateLimitFilter;
import com.chaos.gateway.filter.GatewayRequestSanitizeFilter;
import com.chaos.gateway.filter.GatewayResilienceFilter;
import com.chaos.gateway.filter.GatewayTraceFilter;
import com.chaos.gateway.filter.GrayTagFilter;
import com.chaos.gateway.filter.JwtAuthenticationGatewayFilter;
import com.chaos.gateway.filter.OpaqueTokenAuthenticationGatewayFilter;
import com.chaos.gateway.filter.OAuth2ClientAuthenticationGatewayFilterFactory;
import com.chaos.gateway.filter.TenantGatewayFilter;
import com.chaos.gateway.ratelimit.GatewayRateLimitKeyResolver;
import com.chaos.gateway.ratelimit.GatewayRateLimiter;
import com.chaos.gateway.ratelimit.RateLimiterGatewayAdapter;
import com.chaos.gateway.security.CachingReactiveOpaqueTokenIntrospector;
import com.chaos.gateway.security.GatewayJwtDecoders;
import com.chaos.security.api.access.AuthorizationManager;
import com.chaos.security.api.access.AuthorizationManagerBuilder;
import com.chaos.security.api.access.AuthorizationPolicySource;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.NoopJwtRevocationService;
import com.chaos.tenant.TenantAccessValidator;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.annotation.Order;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.introspection.NimbusReactiveOpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * Gateway starter 自动装配。
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(afterName = "com.chaos.autoconfigure.tenant.ChaosTenantAutoConfiguration")
@ConditionalOnClass(value = GlobalFilter.class, name = {
        "com.chaos.gateway.config.ChaosGatewayProperties",
        // 网关鉴权过滤器与安全过滤器链直接依赖 Spring Security 响应式 OAuth2 资源服务器。
        "org.springframework.security.config.web.server.ServerHttpSecurity",
        "org.springframework.security.oauth2.jwt.ReactiveJwtDecoder",
        "org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector"
})
@EnableWebFluxSecurity
// @EnableWebFluxSecurity 与 Servlet 安全配置冲突，网关治理只在响应式应用中装配。
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@EnableConfigurationProperties({ChaosGatewayProperties.class, ChaosResourceServerProperties.class})
public class ChaosGatewayAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosGatewayAutoConfiguration.class);

    /**
     * Gateway CORS 集成。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(CorsWebFilter.class)
    @ConditionalOnProperty(prefix = "chaos.gateway.cors", name = "enabled", havingValue = "true")
    static class GatewayCorsConfiguration {

        /**
         * 在路由匹配和鉴权前处理跨域请求，未命中 Gateway 路由的预检请求也由该过滤器响应。
         */
        @Bean
        @Order(Ordered.HIGHEST_PRECEDENCE)
        @ConditionalOnMissingBean(CorsWebFilter.class)
        CorsWebFilter chaosGatewayCorsWebFilter(ChaosGatewayProperties properties) {
            ChaosGatewayProperties.Cors cors = properties.getCors();
            UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
            source.registerCorsConfiguration(cors.getPathPattern(), toCorsConfiguration(cors));
            return new CorsWebFilter(source);
        }

        private static CorsConfiguration toCorsConfiguration(ChaosGatewayProperties.Cors cors) {
            if (cors.getAllowedOrigins().isEmpty()) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "网关已开启 CORS 但没有配置允许的来源",
                        "chaos.gateway.cors.enabled=true 且 allowed-origins 为空，浏览器预检请求无法通过",
                        "配置 chaos.gateway.cors.allowed-origins，只填写需要访问网关的精确来源"));
            }
            if (cors.isAllowCredentials() && cors.getAllowedOrigins().contains("*")) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "网关 CORS 不允许在携带凭据时使用通配来源",
                        "chaos.gateway.cors.allow-credentials=true 且 allowed-origins 包含 *，浏览器会拒绝该响应",
                        "把 chaos.gateway.cors.allowed-origins 改为需要访问网关的精确来源，或关闭 allow-credentials"));
            }
            CorsConfiguration configuration = new CorsConfiguration();
            configuration.setAllowedOrigins(cors.getAllowedOrigins());
            configuration.setAllowedMethods(cors.getAllowedMethods());
            configuration.setAllowedHeaders(cors.getAllowedHeaders());
            configuration.setExposedHeaders(cors.getExposedHeaders());
            configuration.setAllowCredentials(cors.isAllowCredentials());
            configuration.setMaxAge(cors.getMaxAge().toSeconds());
            return configuration;
        }
    }

    /**
     * 禁用 Spring Security 默认拦截，认证由 Chaos Gateway Filter 处理。
     */
    @Bean
    @ConditionalOnMissingBean(SecurityWebFilterChain.class)
    public SecurityWebFilterChain gatewaySecurityFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .authorizeExchange(exchanges -> exchanges.anyExchange().permitAll())
                .build();
    }

    /**
     * 注册 Gateway trace 过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    public GatewayTraceFilter gatewayTraceFilter() {
        return new GatewayTraceFilter();
    }

    /**
     * 注册入站请求净化过滤器：剔除内部身份请求头、拒绝歧义路径、按可信代理解析客户端 IP。
     */
    @Bean
    @ConditionalOnMissingBean
    public GatewayRequestSanitizeFilter gatewayRequestSanitizeFilter(ChaosGatewayProperties properties) {
        return new GatewayRequestSanitizeFilter(properties);
    }

    /**
     * 注册 IP 黑名单过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    public BlacklistFilter blacklistFilter(
            ChaosGatewayProperties properties,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider) {
        return new BlacklistFilter(
                properties,
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new)
        );
    }

    /**
     * 注册网关默认本地限流器。
     *
     * <p>复用 chaos-core 的 {@link InMemoryRateLimiter}（滑动窗口 + LRU 淘汰），只在容器中没有任何
     * {@link RateLimiter} 时注册：引入 chaos-redis-starter 时 Redis 集群限流会先行注册并被网关直接复用。</p>
     */
    @Bean
    @ConditionalOnMissingBean(RateLimiter.class)
    @UnsafeForProduction(value = InMemoryRateLimiter.class, message = "chaos-gateway: 生产环境不能使用 InMemoryRateLimiter，请引入 chaos-redis-starter 或接入分布式限流实现")
    public RateLimiter gatewayLocalRateLimiter(ChaosGatewayProperties properties) {
        return new InMemoryRateLimiter(properties.getRateLimit().getMaxLocalKeys());
    }

    /**
     * 注册默认 Gateway 响应式限流端口。
     *
     * <p>内存实现不阻塞，直接在当前线程执行；其他实现（Redis 等）默认视为阻塞调用，切换到 boundedElastic，
     * 避免阻塞 Netty 事件循环。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public GatewayRateLimiter gatewayRateLimiter(RateLimiter rateLimiter) {
        Scheduler scheduler = rateLimiter instanceof InMemoryRateLimiter
                ? Schedulers.immediate()
                : Schedulers.boundedElastic();
        return new RateLimiterGatewayAdapter(rateLimiter, scheduler);
    }

    /**
     * 注册网关默认空 JWT 撤销服务兜底 Bean。
     *
     * <p>仅当网关开启鉴权、使用 JWT 模式、开启网关验签与撤销黑名单检查且容器内不存在 {@link JwtRevocationService}
     * （例如未引入 {@code chaos-redis-starter}）时注册，配合 {@link ProductionSafetyEnforcer} 在生产模式下统一 fail-fast 阻断启动，
     * 防止生产网关静默跳过注销/踢人黑名单校验。</p>
     */
    @Bean
    @Conditional(GatewayJwtRevocationFallbackCondition.class)
    @ConditionalOnMissingBean(JwtRevocationService.class)
    @UnsafeForProduction(
            value = NoopJwtRevocationService.class,
            message = "chaos-gateway: 生产环境不能使用 NoopJwtRevocationService，请引入 chaos-redis-starter 接入 Redis JWT 黑名单，或显式设置 chaos.gateway.jwt.revocation-check-enabled=false")
    public JwtRevocationService gatewayNoopJwtRevocationService() {
        return new NoopJwtRevocationService();
    }

    /**
     * 注册生产安全检查器（与全局 {@link ProductionSafetyEnforcer} 按类型去重）。
     */
    @Bean
    @ConditionalOnMissingBean(ProductionSafetyEnforcer.class)
    public ProductionSafetyEnforcer chaosGatewayProductionSafetyChecker(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory) {
        return new ProductionSafetyEnforcer(environment, beanFactory);
    }

    /**
     * 启动时校验 JWT 鉴权所需的解码器。
     *
     * <p>开启鉴权、token 类型为 JWT 且开启网关验签时，如果既没有配置 {@code chaos.gateway.jwt.jwk-set-uri}
     * 也没有自定义 {@link ReactiveJwtDecoder}，网关会对所有需要鉴权的请求返回 401（"jwt decoder is missing"）。
     * 这类问题在启动时就能确定，直接阻断启动并给出修复方式，比上线后全站 401 更容易排查。</p>
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosGatewayJwtDecoderVerifier")
    public SmartInitializingSingleton chaosGatewayJwtDecoderVerifier(
            ChaosGatewayProperties properties,
            ChaosResourceServerProperties resourceServerProperties,
            ObjectProvider<ReactiveJwtDecoder> jwtDecoderProvider) {
        return () -> {
            if (properties.isAuthEnabled()
                    && usesJwt(properties, resourceServerProperties)
                    && properties.getJwt().isValidationEnabled()
                    && jwtDecoderProvider.getIfAvailable() == null) {
                throw new ChaosDiagnosticException(missingJwtDecoderDiagnostic());
            }
        };
    }

    /**
     * 网关缺少 JWT 解码器时的诊断信息。
     */
    static ChaosDiagnostic missingJwtDecoderDiagnostic() {
        return new ChaosDiagnostic(
                "网关开启了 JWT 鉴权，但没有可用的 JWT 解码器",
                List.of(
                        "chaos.gateway.auth-enabled=true 且 chaos.security.token.type=JWT（默认值）",
                        "未配置 chaos.gateway.jwt.jwk-set-uri，也没有自定义 ReactiveJwtDecoder Bean，所有需要鉴权的请求都会返回 401"),
                List.of(
                        "配置 chaos.gateway.jwt.jwk-set-uri（授权服务器的 /oauth2/jwks 地址），并建议同时配置 issuer-uri 与 audiences",
                        "使用引用 token 时配置 chaos.security.token.type=OPAQUE 与 chaos.security.opaque-token.*",
                        "网关不负责验签（由下游资源服务验签）时设置 chaos.gateway.jwt.validation-enabled=false"));
    }

    /**
     * 注册默认 Gateway 限流 key 解析器。
     */
    @Bean
    @ConditionalOnMissingBean
    public GatewayRateLimitKeyResolver gatewayRateLimitKeyResolver(ChaosGatewayProperties properties) {
        return new GatewayRateLimitKeyResolver(properties.getTrustedProxies());
    }

    /**
     * 注册 Gateway 全局限流过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    public GatewayRateLimitFilter gatewayRateLimitFilter(
            ChaosGatewayProperties properties,
            GatewayRateLimiter rateLimiter,
            GatewayRateLimitKeyResolver keyResolver,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new GatewayRateLimitFilter(properties, rateLimiter, keyResolver, metricsProvider.getIfAvailable());
    }

    /**
     * 注册灰度标签过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    public GrayTagFilter grayTagFilter(ChaosGatewayProperties properties) {
        return new GrayTagFilter(properties);
    }

    /**
     * 租户状态治理（chaos-tenant 为 chaos-gateway 的可选依赖）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "com.chaos.tenant.TenantAccessValidator")
    static class TenantGatewayConfiguration {

        /**
         * 注册 Gateway 租户状态治理过滤器。
         */
        @Bean
        @ConditionalOnBean(TenantAccessValidator.class)
        @ConditionalOnMissingBean
        TenantGatewayFilter tenantGatewayFilter(
                ChaosGatewayProperties properties,
                TenantAccessValidator tenantAccessValidator,
                ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            return new TenantGatewayFilter(
                    properties,
                    tenantAccessValidator,
                    auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new),
                    metricsProvider.getIfAvailable()
            );
        }
    }

    /**
     * 注册 Bearer token 鉴权过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    public JwtAuthenticationGatewayFilter jwtAuthenticationGatewayFilter(
            ChaosGatewayProperties properties,
            ChaosResourceServerProperties resourceServerProperties,
            ObjectProvider<ReactiveJwtDecoder> jwtDecoderProvider,
            ObjectProvider<JwtRevocationService> jwtRevocationServiceProvider,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new JwtAuthenticationGatewayFilter(
                properties,
                jwtDecoderProvider.getIfAvailable(),
                jwtRevocationServiceProvider.getIfAvailable(),
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new),
                metricsProvider.getIfAvailable(),
                usesJwt(properties, resourceServerProperties)
        );
    }

    /**
     * 注册网关授权决策服务。
     *
     * <p>网关只依赖 chaos-security-api，因此在这里独立组装 RBAC + 配置策略，不复用资源服务器的 Bean。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.gateway.access", name = "enabled", havingValue = "true")
    public AuthorizationManager gatewayAuthorizationManager(
            ChaosGatewayProperties properties,
            ObjectProvider<AuthorizationPolicySource> policySourceProvider) {
        ChaosGatewayProperties.Access access = properties.getAccess();
        return AuthorizationManagerBuilder.create()
                .policyGroupId("chaos-gateway-access")
                .adminRoles(access.getAdminRoles())
                .roleHierarchy(access.getRoleHierarchy())
                .wildcardPermissionEnabled(access.isWildcardPermissionEnabled())
                .combiningAlgorithm(access.getCombiningAlgorithm())
                .policyDefinitions(access.toPolicyDefinitions(), "chaos.gateway.access.policies")
                .policySource(policySourceProvider.getIfAvailable())
                .build();
    }

    /**
     * 注册网关粗粒度鉴权过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(AuthorizationManager.class)
    @ConditionalOnProperty(prefix = "chaos.gateway.access", name = "enabled", havingValue = "true")
    public AccessControlGatewayFilter accessControlGatewayFilter(
            ChaosGatewayProperties properties,
            AuthorizationManager authorizationManager,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
            ObjectProvider<ChaosMetrics> metricsProvider,
            ObjectProvider<Clock> clockProvider) {
        return new AccessControlGatewayFilter(
                properties,
                authorizationManager,
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new),
                metricsProvider.getIfAvailable(),
                clockProvider.getIfAvailable(Clock::systemDefaultZone)
        );
    }

    /**
     * 注册 opaque/reference token 鉴权过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    public OpaqueTokenAuthenticationGatewayFilter opaqueTokenAuthenticationGatewayFilter(
            ChaosGatewayProperties properties,
            ChaosResourceServerProperties resourceServerProperties,
            ObjectProvider<ReactiveOpaqueTokenIntrospector> opaqueTokenIntrospectorProvider,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new OpaqueTokenAuthenticationGatewayFilter(
                properties,
                opaqueTokenIntrospectorProvider.getIfAvailable(),
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new),
                metricsProvider.getIfAvailable(),
                usesOpaque(properties, resourceServerProperties)
        );
    }


    /**
     * 注册按名称注入 OAuth2 保密客户端凭据的路由过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    public OAuth2ClientAuthenticationGatewayFilterFactory oauth2ClientAuthenticationGatewayFilterFactory(
            ChaosGatewayProperties properties) {
        return new OAuth2ClientAuthenticationGatewayFilterFactory(properties);
    }

    /**
     * 根据 JWK Set URI 注册响应式 JWT 解码器，并补齐 iss/aud/算法校验。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(NimbusReactiveJwtDecoder.class)
    @ConditionalOnProperty(prefix = "chaos.gateway.jwt", name = "jwk-set-uri")
    public ReactiveJwtDecoder reactiveJwtDecoder(ChaosGatewayProperties properties, Environment environment) {
        ChaosGatewayProperties.Jwt jwt = properties.getJwt();
        if (jwt.getIssuerUri() == null || jwt.getIssuerUri().isBlank() || jwt.getAudiences().isEmpty()) {
            if (ProductionSafety.isProductionEnvironment(environment)) {
                // 生产环境按生产安全策略处理（默认阻断启动，可用 chaos.production-safety.* 降级为告警）。
                ProductionSafety.report(environment, List.of(
                        "chaos-gateway: 生产环境必须配置 chaos.gateway.jwt.issuer-uri 与 chaos.gateway.jwt.audiences，"
                                + "否则同一 JWKS 为其他客户端或受众签发的 token 也能通过网关"));
            } else {
                LOGGER.warn(ChaosDiagnostic.of(
                        "网关 JWT 校验未限定签发方或受众",
                        "chaos.gateway.jwt.issuer-uri 或 chaos.gateway.jwt.audiences 未配置，同一 JWKS 为其他客户端签发的 token 也能通过网关",
                        "配置 chaos.gateway.jwt.issuer-uri（与授权服务器 chaos.authorization.issuer 一致）和 chaos.gateway.jwt.audiences"
                ).format());
            }
        }
        return GatewayJwtDecoders.create(jwt);
    }

    /**
     * 根据 introspection URI 注册响应式 opaque token introspector。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(NimbusReactiveOpaqueTokenIntrospector.class)
    @Conditional(OpaqueTokenModeCondition.class)
    public ReactiveOpaqueTokenIntrospector reactiveOpaqueTokenIntrospector(
            ChaosGatewayProperties properties,
            ChaosResourceServerProperties resourceServerProperties,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        OpaqueTokenSettings opaqueToken = opaqueTokenSettings(properties, resourceServerProperties);
        if (opaqueToken.introspectionUri() == null || opaqueToken.introspectionUri().isBlank()
                || opaqueToken.clientId() == null || opaqueToken.clientId().isBlank()
                || opaqueToken.clientSecret() == null || opaqueToken.clientSecret().isBlank()) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "网关 opaque token introspection 缺少客户端凭据",
                    "已启用 opaque token，但 " + opaqueToken.configurationPrefix()
                            + " 的 introspection-uri、client-id 或 client-secret 为空，无法调用授权服务器校验 token",
                    "配置 " + opaqueToken.configurationPrefix() + ".introspection-uri/client-id/client-secret"
                            + "（建议通过环境变量注入密钥，例如 client-secret: ${GATEWAY_INTROSPECTION_SECRET}）"));
        }
        NimbusReactiveOpaqueTokenIntrospector delegate = new NimbusReactiveOpaqueTokenIntrospector(
                opaqueToken.introspectionUri(),
                opaqueToken.clientId(),
                opaqueToken.clientSecret()
        );
        return new CachingReactiveOpaqueTokenIntrospector(
                delegate,
                opaqueToken.cacheTtl(),
                opaqueToken.cacheMaxSize(),
                opaqueToken.timeout(),
                metricsProvider.getIfAvailable()
        );
    }

    private static boolean usesJwt(
            ChaosGatewayProperties properties,
            ChaosResourceServerProperties resourceServerProperties) {
        ChaosResourceServerProperties.TokenType type = resourceServerProperties.getToken().getType();
        return type == null
                ? properties.getToken().getType() == ChaosGatewayProperties.TokenType.JWT
                : type == ChaosResourceServerProperties.TokenType.JWT;
    }

    private static boolean usesOpaque(
            ChaosGatewayProperties properties,
            ChaosResourceServerProperties resourceServerProperties) {
        return !usesJwt(properties, resourceServerProperties);
    }

    private static OpaqueTokenSettings opaqueTokenSettings(
            ChaosGatewayProperties properties,
            ChaosResourceServerProperties resourceServerProperties) {
        if (resourceServerProperties.getToken().getType() != null) {
            ChaosResourceServerProperties.OpaqueToken opaqueToken = resourceServerProperties.getOpaqueToken();
            return new OpaqueTokenSettings(
                    opaqueToken.getIntrospectionUri(),
                    opaqueToken.getClientId(),
                    opaqueToken.getClientSecret(),
                    opaqueToken.getCacheTtl(),
                    opaqueToken.getCacheMaxSize(),
                    opaqueToken.getReadTimeout(),
                    "chaos.security.opaque-token"
            );
        }
        ChaosGatewayProperties.OpaqueToken opaqueToken = properties.getOpaqueToken();
        return new OpaqueTokenSettings(
                opaqueToken.getIntrospectionUri(),
                opaqueToken.getClientId(),
                opaqueToken.getClientSecret(),
                opaqueToken.getCacheTtl(),
                opaqueToken.getCacheMaxSize(),
                opaqueToken.getTimeout(),
                "chaos.gateway.opaque-token"
        );
    }

    private record OpaqueTokenSettings(
            String introspectionUri,
            String clientId,
            String clientSecret,
            java.time.Duration cacheTtl,
            int cacheMaxSize,
            java.time.Duration timeout,
            String configurationPrefix) {
    }

    private static final class OpaqueTokenModeCondition extends AnyNestedCondition {

        private OpaqueTokenModeCondition() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(prefix = "chaos.security.token", name = "type", havingValue = "opaque")
        static class UnifiedOpaqueToken {
        }

        @ConditionalOnProperty(prefix = "chaos.gateway.token", name = "type", havingValue = "opaque")
        static class LegacyGatewayOpaqueToken {
        }
    }

    private static final class GatewayJwtRevocationFallbackCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Environment env = context.getEnvironment();
            boolean authEnabled = Boolean.parseBoolean(env.getProperty("chaos.gateway.auth-enabled", "true"));
            boolean validationEnabled = Boolean.parseBoolean(
                    env.getProperty("chaos.gateway.jwt.validation-enabled", "true"));
            boolean revocationEnabled = Boolean.parseBoolean(
                    env.getProperty("chaos.gateway.jwt.revocation-check-enabled", "true"));
            String unifiedType = env.getProperty("chaos.security.token.type");
            String gatewayType = env.getProperty("chaos.gateway.token.type", "JWT");
            boolean jwtMode = unifiedType != null
                    ? "JWT".equalsIgnoreCase(unifiedType.trim())
                    : "JWT".equalsIgnoreCase(gatewayType.trim());
            if (authEnabled && jwtMode && validationEnabled && revocationEnabled) {
                return ConditionOutcome.match("Gateway JWT revocation check is active");
            }
            return ConditionOutcome.noMatch("Gateway JWT revocation check is disabled or not using JWT mode");
        }
    }

    /**
     * 注册 Gateway 访问日志过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.gateway", name = "request-timing-enabled", havingValue = "true", matchIfMissing = true)
    public GatewayAccessLogFilter gatewayAccessLogFilter(
            @org.springframework.beans.factory.annotation.Value("${spring.application.name:application}") String appName,
            @org.springframework.beans.factory.annotation.Value("${spring.profiles.active:default}") String environment) {
        return new GatewayAccessLogFilter(appName, environment);
    }

    /**
     * 注册 Gateway 认证身份 MDC 过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    public GatewayIdentityMdcFilter gatewayIdentityMdcFilter() {
        return new GatewayIdentityMdcFilter();
    }

    /**
     * 注册 Gateway 下游调用阶段耗时过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.gateway", name = "request-timing-enabled", havingValue = "true", matchIfMissing = true)
    public GatewayDownstreamTimingFilter gatewayDownstreamTimingFilter() {
        return new GatewayDownstreamTimingFilter();
    }

    /**
     * 注册 Gateway 路由级断路器、并发舱壁与超时预算过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.gateway.resilience", name = "enabled", havingValue = "true", matchIfMissing = true)
    public GatewayResilienceFilter gatewayResilienceFilter(
            ChaosGatewayProperties properties,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        ChaosGatewayProperties.Resilience resilience = properties.getResilience();
        ResilienceRegistry registry = new ResilienceRegistry(
                "gateway",
                resilience.toDefaultPolicy(),
                resilience.toPolicyOverrides(),
                metricsProvider.getIfAvailable());
        return new GatewayResilienceFilter(registry);
    }

    /**
     * 兼容 1.0.0 四参方法签名。
     */
    public AccessControlGatewayFilter accessControlGatewayFilter(
            ChaosGatewayProperties properties,
            AuthorizationManager authorizationManager,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new AccessControlGatewayFilter(
                properties,
                authorizationManager,
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new),
                metricsProvider.getIfAvailable()
        );
    }

    /**
     * 兼容 1.0.0 四参方法签名。
     */
    public OpaqueTokenAuthenticationGatewayFilter opaqueTokenAuthenticationGatewayFilter(
            ChaosGatewayProperties properties,
            ChaosResourceServerProperties resourceServerProperties,
            ObjectProvider<ReactiveOpaqueTokenIntrospector> opaqueTokenIntrospectorProvider,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider) {
        return new OpaqueTokenAuthenticationGatewayFilter(
                properties,
                opaqueTokenIntrospectorProvider.getIfAvailable(),
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new),
                usesOpaque(properties, resourceServerProperties)
        );
    }

    /**
     * 兼容 1.0.0 双参方法签名。
     */
    public ReactiveOpaqueTokenIntrospector reactiveOpaqueTokenIntrospector(
            ChaosGatewayProperties properties,
            ChaosResourceServerProperties resourceServerProperties) {
        return reactiveOpaqueTokenIntrospector(properties, resourceServerProperties, new ObjectProvider<>() {
            @Override
            public ChaosMetrics getObject(Object... args) {
                return null;
            }

            @Override
            public ChaosMetrics getIfAvailable() {
                return null;
            }

            @Override
            public ChaosMetrics getIfUnique() {
                return null;
            }

            @Override
            public ChaosMetrics getObject() {
                return null;
            }
        });
    }

    /**
     * 注册 Gateway 统一降级异常处理器。
     */
    @Bean
    @ConditionalOnMissingBean
    public GatewayFallbackExceptionHandler gatewayFallbackExceptionHandler(ChaosGatewayProperties properties) {
        return new GatewayFallbackExceptionHandler(properties);
    }
}
