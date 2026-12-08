package com.chaos.autoconfigure.security;

import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.security.access.AccessExpressionEvaluator;
import com.chaos.security.access.AccessSubjectFactory;
import com.chaos.security.access.ClaimsPermissionResolver;
import com.chaos.security.access.PermissionResolver;
import com.chaos.security.access.RequireAccessAspect;
import com.chaos.security.access.SubjectAttributeResolver;
import com.chaos.security.access.env.RequestContextContributor;
import com.chaos.security.access.env.ServletRequestContextContributor;
import com.chaos.security.access.env.TimeContextContributor;
import com.chaos.security.annotation.DataScope;
import com.chaos.security.annotation.Permission;
import com.chaos.security.annotation.RequireAccess;
import com.chaos.security.aop.SecurityAnnotationAdvisor;
import com.chaos.security.api.access.AccessPolicyFactory;
import com.chaos.security.api.access.AuthorizationContextContributor;
import com.chaos.security.api.access.AuthorizationManager;
import com.chaos.security.api.access.AuthorizationPolicy;
import com.chaos.security.api.access.CompositeAuthorizationContextContributor;
import com.chaos.security.api.access.CompositeAuthorizationPolicy;
import com.chaos.security.api.access.DefaultAuthorizationManager;
import com.chaos.security.api.access.MapRoleHierarchy;
import com.chaos.security.api.access.PermissionAuthorizationService;
import com.chaos.security.api.access.RbacAuthorizationPolicy;
import com.chaos.security.api.auth.LoginUserProvider;
import com.chaos.security.api.datascope.DataScopeAuthorizationService;
import com.chaos.security.api.signature.ApiCredentialProvider;
import com.chaos.security.api.signature.ApiSignatureProperties;
import com.chaos.security.api.signature.ApiSignatureVerifier;
import com.chaos.security.api.signature.InMemoryNonceStore;
import com.chaos.security.api.signature.NonceStore;
import com.chaos.security.api.signature.StaticApiCredentialProvider;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.NoopJwtRevocationService;
import com.chaos.security.auth.SecurityContextLoginUserProvider;
import com.chaos.security.auth.SecurityUtils;
import com.chaos.security.config.ChaosSecurityProperties;
import com.chaos.security.context.SecurityContextRequestFilter;
import com.chaos.security.oauth2.CachingOpaqueTokenIntrospector;
import com.chaos.security.oauth2.ChaosBearerTokenAuthenticationEntryPoint;
import com.chaos.security.oauth2.LoginUserJwtAuthenticationConverter;
import com.chaos.security.oauth2.LoginUserOpaqueTokenAuthenticationConverter;
import com.chaos.security.permission.DataScopeAspect;
import com.chaos.security.permission.DefaultPermissionCheckService;
import com.chaos.security.permission.PermissionAspect;
import com.chaos.security.permission.PermissionCheckService;
import com.chaos.security.service.ServiceDelegationFilter;
import com.chaos.security.signature.ApiSignatureFilter;
import com.chaos.security.token.JwtRevocationFilter;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.aop.Advisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.support.BasicAuthenticationInterceptor;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.introspection.NimbusOpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.client.RestTemplate;

/**
 * Resource Server 安全自动装配。
 *
 * <p>显式声明先于 Spring Boot 默认安全自动装配执行：本类以 {@code @ConditionalOnMissingBean(SecurityFilterChain)}
 * 注册资源服务器过滤器链，如果晚于 Boot 默认配置，Boot 的表单登录过滤器链会先注册，导致本链被跳过。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(beforeName = {
        "org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration",
        "org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.OAuth2ResourceServerAutoConfiguration"
})
@ConditionalOnClass(value = HttpSecurity.class, name = "com.chaos.security.config.ChaosSecurityProperties")
@ConditionalOnProperty(prefix = "chaos.security", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ChaosSecurityProperties.class)
public class ChaosSecurityAutoConfiguration {

    /**
     * 安全注解 Advisor 的顺序：在事务等默认最低优先级 Advisor 之外执行，权限不足时不会开启事务。
     */
    static final int SECURITY_ADVISOR_ORDER = Ordered.LOWEST_PRECEDENCE - 100;

    /**
     * 访问主体工厂，由本类的 {@link #chaosAccessSubjectFactory} 注册，业务侧可以覆盖。
     *
     * <p>用字段注入而不是给已发布的 {@code @Bean} 方法加参数：已发布的 {@code @Bean} 方法签名
     * 属于公开 API，MINOR 版本改签名会被 japicmp 兼容门禁拦下。</p>
     */
    @Autowired
    private ObjectProvider<AccessSubjectFactory> accessSubjectFactoryProvider;

    @Autowired
    private ObjectProvider<AuditEventPublisher> auditEventPublisherProvider;

    @Autowired
    private ObjectProvider<ChaosMetrics> metricsProvider;

    @Autowired(required = false)
    private ObjectProvider<MessageSource> messageSourceProvider;

    /**
     * 注册 JWT 到 LoginUser 的转换器。
     */
    @Bean
    @ConditionalOnMissingBean
    public LoginUserJwtAuthenticationConverter loginUserJwtAuthenticationConverter() {
        return new LoginUserJwtAuthenticationConverter();
    }

    /**
     * 注册 opaque token 到 LoginUser 的转换器。
     */
    @Bean
    @ConditionalOnMissingBean
    public LoginUserOpaqueTokenAuthenticationConverter loginUserOpaqueTokenAuthenticationConverter() {
        return new LoginUserOpaqueTokenAuthenticationConverter();
    }

    /**
     * 注册资源服务器安全过滤器链。
     */
    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain.class)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            ChaosSecurityProperties properties,
            LoginUserJwtAuthenticationConverter converter,
            LoginUserOpaqueTokenAuthenticationConverter opaqueTokenConverter,
            ObjectProvider<OpaqueTokenIntrospector> opaqueTokenIntrospectorProvider,
            JwtRevocationFilter jwtRevocationFilter,
            SecurityContextRequestFilter securityContextRequestFilter,
            ObjectProvider<ApiSignatureVerifier> apiSignatureVerifier) throws Exception {
        ChaosMetrics metrics = resolveMetrics();
        AuditEventPublisher auditPublisher = resolveAuditEventPublisher();
        AuthenticationEntryPoint resourceServerEntryPoint = new ChaosBearerTokenAuthenticationEntryPoint(metrics);
        http.csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(properties.getPermitAll()).permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(resourceServerEntryPoint))
                .oauth2ResourceServer(resourceServer -> {
                    resourceServer.authenticationEntryPoint(resourceServerEntryPoint);
                    if (properties.getToken().getType() == ChaosSecurityProperties.TokenType.OPAQUE) {
                        resourceServer.opaqueToken(opaque -> {
                            opaque.authenticationConverter(opaqueTokenConverter);
                            OpaqueTokenIntrospector introspector = opaqueTokenIntrospectorProvider.getIfAvailable();
                            if (introspector != null) {
                                opaque.introspector(introspector);
                            }
                        });
                        return;
                    }
                    resourceServer.jwt(jwt -> jwt.jwtAuthenticationConverter(converter));
                })
                .addFilterAfter(jwtRevocationFilter, BearerTokenAuthenticationFilter.class)
                .addFilterAfter(securityContextRequestFilter, JwtRevocationFilter.class);
        ChaosSecurityProperties.ServiceDelegation delegation = properties.getServiceDelegation();
        if (delegation.isEnabled()) {
            // 不注册为顶层 Servlet Filter Bean，只在安全链内按顺序挂载。
            ServiceDelegationFilter delegationFilter = new ServiceDelegationFilter(
                    delegation.getRequiredScope(),
                    delegation.toCallerMap(),
                    delegation.getTenantHeader(),
                    delegation.getOperatorHeader(),
                    delegation.getMaxBodyBytes(),
                    delegation.isRequireOperator(),
                    delegation.getPaths());
            http.addFilterAfter(delegationFilter, SecurityContextRequestFilter.class);
        }
        ApiSignatureVerifier verifier = apiSignatureVerifier.getIfAvailable();
        if (verifier != null) {
            // 不注册为 Bean：避免 Spring Boot 把它再注册成一个容器级 Filter。
            ApiSignatureProperties apiSignature = properties.getApiSignature();
            http.addFilterBefore(
                    new ApiSignatureFilter(
                            verifier,
                            apiSignature.getPaths(),
                            apiSignature.getMaxBodyBytes(),
                            auditPublisher,
                            metrics,
                            resolveSignatureMessageSource()),
                    BearerTokenAuthenticationFilter.class);
        }
        if (properties.isHttpBasicEnabled()) {
            http.httpBasic(Customizer.withDefaults());
        } else {
            http.httpBasic(AbstractHttpConfigurer::disable);
        }
        return http.build();
    }

    /**
     * 根据 chaos 配置注册 opaque token introspection 客户端。
     *
     * <p>默认的 {@code NimbusOpaqueTokenIntrospector(uri, clientId, secret)} 使用无超时的 RestTemplate，
     * 且每个请求都远程调用授权服务器。这里显式设置连接/读取超时，并包一层短期成功结果缓存，
     * 避免授权服务器抖动拖垮资源服务线程池。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.security.opaque-token", name = "introspection-uri")
    public OpaqueTokenIntrospector opaqueTokenIntrospector(ChaosSecurityProperties properties) {
        ChaosSecurityProperties.OpaqueToken opaqueToken = properties.getOpaqueToken();
        if (opaqueToken.getClientId() == null || opaqueToken.getClientId().isBlank()
                || opaqueToken.getClientSecret() == null || opaqueToken.getClientSecret().isBlank()) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "资源服务 opaque token introspection 缺少客户端凭据",
                    "已配置 chaos.security.opaque-token.introspection-uri，但 client-id 或 client-secret 为空，无法调用授权服务器校验 token",
                    "配置 chaos.security.opaque-token.client-id 与 chaos.security.opaque-token.client-secret"
                            + "（建议通过环境变量注入密钥）；使用 JWT 时改为 chaos.security.token.type=JWT 并删除 opaque-token 配置"));
        }
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        if (opaqueToken.getConnectTimeout() != null) {
            requestFactory.setConnectTimeout(opaqueToken.getConnectTimeout());
        }
        if (opaqueToken.getReadTimeout() != null) {
            requestFactory.setReadTimeout(opaqueToken.getReadTimeout());
        }
        RestTemplate restTemplate = new RestTemplate(requestFactory);
        restTemplate.getInterceptors().add(
                new BasicAuthenticationInterceptor(opaqueToken.getClientId(), opaqueToken.getClientSecret()));
        OpaqueTokenIntrospector remote = new NimbusOpaqueTokenIntrospector(
                opaqueToken.getIntrospectionUri(),
                restTemplate
        );
        return new CachingOpaqueTokenIntrospector(
                remote,
                opaqueToken.getCacheTtl(),
                opaqueToken.getCacheMaxSize(),
                resolveMetrics());
    }

    /**
     * 注册用户和租户上下文同步过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public SecurityContextRequestFilter securityContextRequestFilter() {
        return new SecurityContextRequestFilter();
    }

    /**
     * 注册基于 Spring Security 上下文的登录用户提供者。
     *
     * <p>chaos-mybatis 等只依赖 chaos-security-api 的模块通过该 SPI 获取当前用户，而不是直接调用 {@code SecurityUtils}。</p>
     */
    @Bean
    @ConditionalOnMissingBean(LoginUserProvider.class)
    public LoginUserProvider loginUserProvider() {
        return new SecurityContextLoginUserProvider();
    }

    /**
     * 注册默认空 JWT 撤销服务。
     */
    @Bean
    @ConditionalOnMissingBean
    public JwtRevocationService jwtRevocationService() {
        return new NoopJwtRevocationService();
    }

    /**
     * 开放 API 签名校验装配，{@code chaos.security.api-signature.enabled=true} 时生效。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "chaos.security.api-signature", name = "enabled", havingValue = "true")
    static class ApiSignatureConfiguration {

        /**
         * 基于配置的调用方凭据；调用方较多时注册自己的 {@link ApiCredentialProvider}。
         */
        @Bean
        @ConditionalOnMissingBean
        ApiCredentialProvider apiCredentialProvider(ChaosSecurityProperties properties) {
            return new StaticApiCredentialProvider(properties.getApiSignature().toCredentials());
        }

        /**
         * 单进程内存 nonce 存储，仅用于开发；引入 chaos-redis-starter 后使用 Redis 实现。
         */
        @Bean
        @ConditionalOnMissingBean
        @UnsafeForProduction(value = InMemoryNonceStore.class,
                message = "chaos-security: 生产环境不能使用 InMemoryNonceStore，多实例时无法阻止跨实例重放，请引入 chaos-redis-starter")
        NonceStore inMemoryNonceStore() {
            return new InMemoryNonceStore();
        }

        @Bean
        @ConditionalOnMissingBean
        ApiSignatureVerifier apiSignatureVerifier(ApiCredentialProvider apiCredentialProvider, NonceStore nonceStore,
                ChaosSecurityProperties properties, ObjectProvider<Clock> clock) {
            return new ApiSignatureVerifier(apiCredentialProvider, nonceStore, properties.getApiSignature().getWindow(),
                    clock.getIfAvailable(Clock::systemUTC));
        }
    }

    /**
     * 生产环境禁止使用空 JWT 撤销服务。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosSecurityProductionSafetyChecker")
    public SmartInitializingSingleton chaosSecurityProductionSafetyChecker(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory,
            ChaosSecurityProperties properties) {
        return () -> {
            if (properties.getToken().getType() != ChaosSecurityProperties.TokenType.JWT
                    || !properties.getJwt().isRevocationCheckEnabled()) {
                return;
            }
            ProductionSafety.warnUnsafeDefaultBeans(
                    environment,
                    beanFactory,
                    Map.of(
                            NoopJwtRevocationService.class.getName(),
                            "chaos-security: 生产环境不能使用 NoopJwtRevocationService，请引入 Redis JWT 黑名单实现或关闭 JWT 撤销检查"
                    )
            );
        };
    }

    /**
     * 注册 JWT 撤销检查过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public JwtRevocationFilter jwtRevocationFilter(
            JwtRevocationService revocationService,
            ChaosSecurityProperties properties) {
        return new JwtRevocationFilter(
                revocationService,
                properties,
                resolveAuditEventPublisher(),
                resolveMetrics());
    }

    /**
     * 注册默认 RBAC 授权策略。
     */
    @Bean
    @ConditionalOnMissingBean(RbacAuthorizationPolicy.class)
    public RbacAuthorizationPolicy rbacAuthorizationPolicy(ChaosSecurityProperties properties) {
        ChaosSecurityProperties.Access access = properties.getAccess();
        return new RbacAuthorizationPolicy(
                "rbac",
                Set.copyOf(access.getAdminRoles()),
                new MapRoleHierarchy(access.getRoleHierarchy()),
                access.isWildcardPermissionEnabled());
    }

    /**
     * 把 {@code chaos.security.access.policies} 配置的 ABAC 策略注册为一条组合策略。
     *
     * <p>组内按 {@code chaos.security.access.combining-algorithm} 合并；组合策略与 RBAC 之间恒为拒绝优先，
     * 保证配置里的 DENY 规则一定能否决 RBAC 的放行。</p>
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosConfiguredAccessPolicy")
    public CompositeAuthorizationPolicy chaosConfiguredAccessPolicy(ChaosSecurityProperties properties) {
        ChaosSecurityProperties.Access access = properties.getAccess();
        return new CompositeAuthorizationPolicy(
                "chaos-configured-access",
                AccessPolicyFactory.create(access.toPolicyDefinitions(), "chaos.security.access.policies"),
                access.getCombiningAlgorithm());
    }

    /**
     * 注册默认权限解析器：直接使用令牌里的权限。
     */
    @Bean
    @ConditionalOnMissingBean
    public PermissionResolver permissionResolver() {
        return new ClaimsPermissionResolver();
    }

    /**
     * 注册访问主体工厂。
     */
    @Bean
    @ConditionalOnMissingBean
    public AccessSubjectFactory chaosAccessSubjectFactory(
            PermissionResolver permissionResolver,
            ObjectProvider<SubjectAttributeResolver> subjectAttributeResolvers) {
        return new AccessSubjectFactory(permissionResolver, subjectAttributeResolvers.orderedStream().toList());
    }

    /**
     * 注册 {@code @RequireAccess} 表达式求值器。
     */
    @Bean
    @ConditionalOnMissingBean
    public AccessExpressionEvaluator accessExpressionEvaluator() {
        return new AccessExpressionEvaluator();
    }

    /**
     * 注册时间环境属性贡献者。
     */
    @Bean
    @ConditionalOnMissingBean
    public TimeContextContributor timeContextContributor() {
        return new TimeContextContributor();
    }

    /**
     * 注册请求上下文环境属性贡献者。
     */
    @Bean
    @ConditionalOnMissingBean
    public RequestContextContributor requestContextContributor() {
        return new RequestContextContributor();
    }

    /**
     * 把所有环境属性贡献者合并成一个，使用方只依赖单个贡献者。
     */
    @Bean
    @ConditionalOnMissingBean(CompositeAuthorizationContextContributor.class)
    public CompositeAuthorizationContextContributor chaosAuthorizationContextContributor(
            ObjectProvider<AuthorizationContextContributor> contextContributors) {
        return new CompositeAuthorizationContextContributor(contextContributors.orderedStream()
                .filter(contributor -> !(contributor instanceof CompositeAuthorizationContextContributor))
                .toList());
    }

    /**
     * 注册 {@code @RequireAccess} 统一授权 Advisor。
     *
     * <p>按运行时 Bean 类匹配类级注解，继承自未加注解父类的方法同样受保护；拦截器在第一次调用时才创建，
     * 避免提前初始化授权相关 Bean。业务侧声明自己的 {@link RequireAccessAspect} Bean 时让位。</p>
     */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnMissingBean(value = RequireAccessAspect.class, name = "chaosRequireAccessAdvisor")
    public static Advisor chaosRequireAccessAdvisor(
            ObjectProvider<AuthorizationManager> authorizationManagerProvider,
            ObjectProvider<AccessSubjectFactory> accessSubjectFactoryProvider,
            ObjectProvider<AccessExpressionEvaluator> accessExpressionEvaluatorProvider,
            ObjectProvider<CompositeAuthorizationContextContributor> authorizationContextContributorProvider,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new SecurityAnnotationAdvisor(RequireAccess.class, () -> new RequireAccessAspect(
                authorizationManagerProvider.getObject(),
                accessSubjectFactoryProvider.getIfAvailable(),
                accessExpressionEvaluatorProvider.getIfAvailable(),
                authorizationContextContributorProvider.getIfAvailable(),
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new),
                metricsProvider.getIfAvailable()), SECURITY_ADVISOR_ORDER);
    }

    /**
     * 注册默认授权决策服务。
     */
    @Bean
    @ConditionalOnMissingBean
    public AuthorizationManager authorizationManager(List<AuthorizationPolicy> policies) {
        return new DefaultAuthorizationManager(policies);
    }

    /**
     * 注册权限编码授权服务。
     */
    @Bean
    @ConditionalOnMissingBean
    public PermissionAuthorizationService permissionAuthorizationService(AuthorizationManager authorizationManager) {
        return new PermissionAuthorizationService(
                authorizationManager,
                accessSubjectFactoryProvider == null
                        ? new AccessSubjectFactory(null)
                        : accessSubjectFactoryProvider.getIfAvailable(() -> new AccessSubjectFactory(null)));
    }

    /**
     * 把统一权限授权服务注册到 {@link SecurityUtils}，使静态 hasPermission 与 {@code @Permission} 判定一致。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosSecurityUtilsInitializer")
    public SmartInitializingSingleton chaosSecurityUtilsInitializer(
            ObjectProvider<PermissionAuthorizationService> permissionAuthorizationServiceProvider) {
        return () -> SecurityUtils.setPermissionAuthorizationService(
                permissionAuthorizationServiceProvider.getIfUnique());
    }

    /**
     * 注册数据权限授权服务。
     */
    @Bean
    @ConditionalOnMissingBean
    public DataScopeAuthorizationService dataScopeAuthorizationService(AuthorizationManager authorizationManager) {
        return new DataScopeAuthorizationService(authorizationManager);
    }

    /**
     * 注册默认权限校验服务。
     */
    @Bean
    @ConditionalOnMissingBean
    public PermissionCheckService permissionCheckService(PermissionAuthorizationService authorizationService) {
        return new DefaultPermissionCheckService(authorizationService);
    }

    /**
     * 注册 {@code @Permission} 方法权限 Advisor。
     *
     * <p>按运行时 Bean 类匹配类级注解，继承方法同样受保护；空权限编码 fail-closed。
     * 业务侧声明自己的 {@link PermissionAspect} Bean 时让位。</p>
     */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnMissingBean(value = PermissionAspect.class, name = "chaosPermissionAdvisor")
    public static Advisor chaosPermissionAdvisor(
            ObjectProvider<PermissionCheckService> permissionCheckServiceProvider,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new SecurityAnnotationAdvisor(Permission.class, () -> new PermissionAspect(
                permissionCheckServiceProvider.getObject(),
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new),
                metricsProvider.getIfAvailable()), SECURITY_ADVISOR_ORDER);
    }

    /**
     * 确保容器中存在 AOP 自动代理创建器，使 {@code @Permission}/{@code @RequireAccess} 等安全 Advisor 生效。
     *
     * <p>声明为 {@code static} 是因为 {@code BeanDefinitionRegistryPostProcessor} 在常规 Bean 之前实例化，
     * 非静态方法会迫使本配置类过早初始化。业务未引入 {@code spring-boot-starter-aop} 时安全切面依然可用。</p>
     *
     * @return 注册自动代理创建器的后置处理器
     */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnMissingBean(name = "chaosSecurityAutoProxyRegistrar")
    public static org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor chaosSecurityAutoProxyRegistrar() {
        return new org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor() {
            @Override
            public void postProcessBeanDefinitionRegistry(
                    org.springframework.beans.factory.support.BeanDefinitionRegistry registry) {
                org.springframework.aop.config.AopConfigUtils.registerAutoProxyCreatorIfNecessary(registry);
            }
        };
    }

    /**
     * 兼容 1.0.0 方法签名（供编程式构造与二进制兼容门禁复用）。
     */
    public RequireAccessAspect requireAccessAspect(
            AuthorizationManager authorizationManager,
            AccessSubjectFactory accessSubjectFactory,
            AccessExpressionEvaluator accessExpressionEvaluator,
            CompositeAuthorizationContextContributor authorizationContextContributor,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new RequireAccessAspect(
                authorizationManager,
                accessSubjectFactory,
                accessExpressionEvaluator,
                authorizationContextContributor,
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new),
                metricsProvider.getIfAvailable());
    }

    /**
     * 兼容 1.0.0 方法签名（供编程式构造与二进制兼容门禁复用）。
     */
    public PermissionAspect permissionAspect(
            PermissionCheckService permissionCheckService,
            ObjectProvider<AuditEventPublisher> auditEventPublisherProvider,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new PermissionAspect(
                permissionCheckService,
                auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new),
                metricsProvider.getIfAvailable());
    }

    /**
     * 兼容 1.0.0 方法签名（供编程式构造与二进制兼容门禁复用）。
     */
    public DataScopeAspect dataScopeAspect() {
        return new DataScopeAspect();
    }

    /**
     * 兼容 1.0.0 方法签名（供编程式构造与二进制兼容门禁复用）。
     */
    public static Advisor chaosDataScopeAdvisor() {
        return new SecurityAnnotationAdvisor(DataScope.class, DataScopeAspect::new, SECURITY_ADVISOR_ORDER + 10);
    }

    /**
     * 注册 {@code @DataScope} 数据权限上下文 Advisor。
     *
     * <p>顺序在权限 Advisor 之内：先通过权限校验，再通过 {@link AccessSubjectFactory} 解析部门等扩展主体属性并设置数据权限上下文。</p>
     */
    @Bean(name = "chaosDataScopeAdvisor")
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnMissingBean(value = DataScopeAspect.class, name = "chaosDataScopeAdvisor")
    public static Advisor chaosDataScopeAdvisor(
            ObjectProvider<AccessSubjectFactory> accessSubjectFactoryProvider,
            ObjectProvider<DataScopeAuthorizationService> dataScopeAuthorizationServiceProvider,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new SecurityAnnotationAdvisor(
                DataScope.class,
                () -> new DataScopeAspect(
                        accessSubjectFactoryProvider::getIfAvailable,
                        dataScopeAuthorizationServiceProvider::getIfAvailable,
                        metricsProvider.getIfAvailable()),
                SECURITY_ADVISOR_ORDER + 10);
    }

    private AuditEventPublisher resolveAuditEventPublisher() {
        return auditEventPublisherProvider == null
                ? new NoopAuditEventPublisher()
                : auditEventPublisherProvider.getIfAvailable(NoopAuditEventPublisher::new);
    }

    private ChaosMetrics resolveMetrics() {
        return metricsProvider == null ? null : metricsProvider.getIfAvailable();
    }

    private MessageSource resolveSignatureMessageSource() {
        ResourceBundleMessageSource coreBundle = new ResourceBundleMessageSource();
        coreBundle.setBasename("com.chaos.core.i18n.messages.chaos-core");
        coreBundle.setDefaultEncoding("UTF-8");
        coreBundle.setFallbackToSystemLocale(false);
        MessageSource applicationMessageSource =
                messageSourceProvider == null ? null : messageSourceProvider.getIfAvailable();
        if (applicationMessageSource == null) {
            return coreBundle;
        }
        return new MessageSource() {
            @Override
            public String getMessage(String code, Object[] args, String defaultMessage, java.util.Locale locale) {
                String resolved = applicationMessageSource.getMessage(code, args, null, locale);
                if (resolved != null) {
                    return resolved;
                }
                return coreBundle.getMessage(code, args, defaultMessage, locale);
            }

            @Override
            public String getMessage(String code, Object[] args, java.util.Locale locale) {
                String resolved = applicationMessageSource.getMessage(code, args, null, locale);
                if (resolved != null) {
                    return resolved;
                }
                return coreBundle.getMessage(code, args, locale);
            }

            @Override
            public String getMessage(
                    org.springframework.context.MessageSourceResolvable resolvable,
                    java.util.Locale locale) {
                try {
                    return applicationMessageSource.getMessage(resolvable, locale);
                } catch (org.springframework.context.NoSuchMessageException ex) {
                    return coreBundle.getMessage(resolvable, locale);
                }
            }
        };
    }

    /**
     * Servlet 环境下的授权环境属性。
     *
     * <p>单独放在嵌套配置里：{@code @Bean} 方法签名引用了 servlet 相关类型，必须先确认这些类存在。</p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "jakarta.servlet.http.HttpServletRequest",
            "org.springframework.web.context.request.RequestContextHolder"
    })
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public static class ServletAccessContextConfiguration {

        /**
         * 注册 Servlet 请求环境属性贡献者。
         */
        @Bean
        @ConditionalOnMissingBean
        public ServletRequestContextContributor servletRequestContextContributor() {
            return new ServletRequestContextContributor();
        }
    }
}
