package com.chaos.autoconfigure.web;

import com.chaos.autoconfigure.support.ProductionSafetyEnforcer;
import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.dict.DictionaryProvider;
import com.chaos.core.dict.EnumDictionaryProvider;
import com.chaos.core.idempotent.IdempotentRecordStore;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.core.idempotent.support.InMemoryIdempotentRecordStore;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.push.InMemoryPushTicketStore;
import com.chaos.core.push.LocalPushRelay;
import com.chaos.core.push.PushRelay;
import com.chaos.core.push.PushTicketStore;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.security.config.ChaosSecurityProperties;
import com.chaos.web.advice.ResultResponseBodyAdvice;
import com.chaos.web.config.ChaosWebMvcConfigurer;
import com.chaos.web.config.ChaosWebProperties;
import com.chaos.web.config.JacksonCustomizer;
import com.chaos.web.config.SafeLongSerializer;
import com.chaos.web.dict.ContextAwareCompositeDictionaryProvider;
import com.chaos.web.dict.DictJacksonModule;
import com.chaos.web.dict.DictionaryController;
import com.chaos.web.exception.ErrorCodeHttpStatusMapper;
import com.chaos.web.exception.GlobalExceptionHandler;
import com.chaos.web.filter.AccessLogFilter;
import com.chaos.web.filter.CurrentSpanProvider;
import com.chaos.web.filter.TraceFilter;
import com.chaos.web.i18n.ErrorMessageResolver;
import com.chaos.web.i18n.MessageSourceErrorMessageResolver;
import com.chaos.web.idempotent.DefaultIdempotentKeyGenerator;
import com.chaos.web.idempotent.Idempotent;
import com.chaos.web.idempotent.IdempotentInterceptor;
import com.chaos.web.idempotent.IdempotentKeyGenerator;
import com.chaos.web.idempotent.IdempotentPayloadCachingFilter;
import com.chaos.web.idempotent.IdempotentResponseReplayFilter;
import com.chaos.web.openapi.ResultOperationCustomizer;
import com.chaos.web.push.PushController;
import com.chaos.web.push.PushReplayHandler;
import com.chaos.web.push.PushService;
import com.chaos.web.push.PushTicketAuthenticationFilter;
import com.chaos.web.push.SseConnectionRegistry;
import com.chaos.web.ratelimit.DefaultRateLimitKeyResolver;
import com.chaos.web.ratelimit.RateLimitInterceptor;
import com.chaos.web.ratelimit.RateLimitKeyResolver;
import com.chaos.web.support.ClientIpResolver;
import com.chaos.web.xss.XssFilter;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.security.OAuthFlow;
import io.swagger.v3.oas.models.security.OAuthFlows;
import io.swagger.v3.oas.models.security.Scopes;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.models.GroupedOpenApi;
import org.springdoc.core.properties.SwaggerUiOAuthProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.DispatcherServlet;

/**
 * Web starter 自动装配。
 *
 * <p>仅在 Servlet Web 应用中生效；WebFlux 网关等响应式应用不应注册 Servlet 过滤器和 MVC 拦截器。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.actuate.autoconfigure.tracing.MicrometerTracingAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.tracing.BraveAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.tracing.OpenTelemetryTracingAutoConfiguration"
})
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(value = DispatcherServlet.class, name = "com.chaos.web.config.ChaosWebProperties")
@EnableConfigurationProperties(ChaosWebProperties.class)
public class ChaosWebAutoConfiguration {

    /**
     * Boot {@code ServerHttpObservationFilter} 的默认顺序为 {@code HIGHEST_PRECEDENCE + 1}；
     * 存在外部追踪时 TraceFilter 必须排在它之后才能读取到已创建的服务端 span。
     */
    private static final int TRACE_FILTER_ORDER_WITH_TRACING = Ordered.HIGHEST_PRECEDENCE + 2;

    /**
     * SSE 一次性连接票据身份兑换过滤器顺序：排在 Spring Security 过滤器链（{@code -100}）之后、
     * 租户状态过滤器（{@code -90}）之前。
     */
    private static final int PUSH_TICKET_FILTER_ORDER = -95;

    /**
     * 幂等响应采集过滤器顺序。
     */
    private static final int IDEMPOTENT_REPLAY_FILTER_ORDER = Ordered.LOWEST_PRECEDENCE - 100;

    /**
     * 注册全局异常处理器。
     */
    @Bean
    @ConditionalOnMissingBean
    public GlobalExceptionHandler globalExceptionHandler(
            ObjectProvider<ErrorCodeHttpStatusMapper> mapperProvider,
            ObjectProvider<ErrorMessageResolver> messageResolverProvider) {
        return new GlobalExceptionHandler(mapperProvider.getIfAvailable(), messageResolverProvider.getIfAvailable());
    }

    /**
     * 注册统一响应包装增强。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web", name = "response-wrap-enabled", havingValue = "true", matchIfMissing = true)
    public ResultResponseBodyAdvice resultResponseBodyAdvice() {
        return new ResultResponseBodyAdvice();
    }

    /** 可选的大整数 JSON 精度保护，不改变普通数量及计数。 */
    @Bean
    @ConditionalOnMissingBean(name = "chaosSafeLongCustomizer")
    public Jackson2ObjectMapperBuilderCustomizer chaosSafeLongCustomizer(ChaosWebProperties properties) {
        return builder -> {
            if (properties.isSafeLongSerialization()) {
                var serializer = new SafeLongSerializer();
                builder.serializerByType(Long.class, serializer).serializerByType(Long.TYPE, serializer);
            }
        };
    }

    /**
     * 注册 Jackson 配置定制器。
     */
    @Bean
    @ConditionalOnMissingBean
    public JacksonCustomizer jacksonCustomizer() {
        return new JacksonCustomizer();
    }

    /**
     * 注册枚举字典，来源为配置 {@code chaos.web.dict.enums}。
     */
    @Bean
    @ConditionalOnMissingBean
    public EnumDictionaryProvider enumDictionaryProvider(ChaosWebProperties properties) {
        Map<String, Class<?>> enums = new LinkedHashMap<>();
        properties.getDict().getEnums().forEach((type, className) -> {
            try {
                enums.put(type, ClassUtils.forName(className, ChaosWebAutoConfiguration.class.getClassLoader()));
            } catch (ClassNotFoundException | LinkageError ex) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "字典 " + type + " 的枚举类不存在：" + className,
                        "chaos.web.dict.enums 中的类名写错，或枚举已改名、移动",
                        "改为实现 DictEnum 的枚举类全名"), ex);
            }
        });
        try {
            return new EnumDictionaryProvider(enums);
        } catch (IllegalArgumentException ex) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of("枚举字典配置无效：" + ex.getMessage(),
                    "chaos.web.dict.enums 登记的类必须是实现 DictEnum 的枚举，且编码不能重复",
                    "让枚举实现 com.chaos.core.dict.DictEnum，检查重复的 code()"), ex);
        }
    }

    /**
     * 注册字典翻译 Jackson 模块：标注 {@code @Dict} 的字段在响应 JSON 中追加 {@code <字段名>Label}。
     */
    @Bean
    @ConditionalOnMissingBean
    public DictJacksonModule dictJacksonModule(ObjectProvider<DictionaryProvider> dictionaryProviders) {
        return new DictJacksonModule(
                new ContextAwareCompositeDictionaryProvider(dictionaryProviders.orderedStream().toList()));
    }

    /**
     * 字典查询接口，{@code chaos.web.dict.endpoint-enabled=true} 时开放。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web.dict", name = "endpoint-enabled", havingValue = "true")
    public DictionaryController dictionaryController(ObjectProvider<DictionaryProvider> dictionaryProviders) {
        return new DictionaryController(
                new ContextAwareCompositeDictionaryProvider(dictionaryProviders.orderedStream().toList()));
    }

    /**
     * 服务端推送（SSE），{@code chaos.web.push.enabled=true} 时生效。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "chaos.web.push", name = "enabled", havingValue = "true")
    static class PushConfiguration {

        private static final String SSE_CONNECT_PERMIT_PATH = "/api/push/connect";

        /**
         * 单实例推送转发；引入 chaos-redis-starter 后由 Redis Pub/Sub 实现替代。
         */
        @Bean
        @ConditionalOnMissingBean
        @UnsafeForProduction(value = LocalPushRelay.class,
                message = "chaos-web: 生产环境不能使用 LocalPushRelay，多实例时连接在其他实例上的用户收不到推送，请引入 chaos-redis-starter")
        PushRelay localPushRelay() {
            return new LocalPushRelay();
        }

        /**
         * 默认内存一次性连接票据存储；多实例生产环境应提供集中式 {@link PushTicketStore} 实现。
         */
        @Bean
        @ConditionalOnMissingBean(PushTicketStore.class)
        @UnsafeForProduction(value = InMemoryPushTicketStore.class,
                message = "chaos-web: 生产环境不能使用 InMemoryPushTicketStore，多实例时一次性 SSE 连接票据无法跨实例兑换，请提供分布式 PushTicketStore 实现")
        PushTicketStore inMemoryPushTicketStore() {
            return new InMemoryPushTicketStore();
        }

        @Bean(destroyMethod = "close")
        @ConditionalOnMissingBean
        SseConnectionRegistry sseConnectionRegistry(PushRelay pushRelay, ChaosWebProperties properties) {
            ChaosWebProperties.Push push = properties.getPush();
            return new SseConnectionRegistry(
                    pushRelay,
                    push.getConnectionTimeout(),
                    push.getHeartbeatInterval(),
                    push.getMaxConnectionsPerUser(),
                    push.getMaxTotalConnections());
        }

        @Bean
        @ConditionalOnMissingBean
        PushService pushService(PushRelay pushRelay, ObjectProvider<ObjectMapper> objectMapper) {
            return new PushService(pushRelay, objectMapper.getIfAvailable(ObjectMapper::new));
        }

        @Bean
        @ConditionalOnMissingBean
        PushController pushController(
                SseConnectionRegistry sseConnectionRegistry,
                PushTicketStore pushTicketStore,
                ChaosWebProperties properties,
                ObjectProvider<PushReplayHandler> replayHandlerProvider) {
            return new PushController(
                    sseConnectionRegistry,
                    pushTicketStore,
                    properties.getPush().getTicketTtl(),
                    replayHandlerProvider.getIfAvailable());
        }

        @Bean
        @ConditionalOnMissingBean(name = "pushTicketAuthenticationFilter")
        FilterRegistrationBean<PushTicketAuthenticationFilter> pushTicketAuthenticationFilter(
                PushTicketStore pushTicketStore) {
            FilterRegistrationBean<PushTicketAuthenticationFilter> registration = new FilterRegistrationBean<>();
            registration.setFilter(new PushTicketAuthenticationFilter(pushTicketStore));
            registration.setOrder(PUSH_TICKET_FILTER_ORDER);
            return registration;
        }

        /**
         * 存在 {@code chaos-security} 时自动将 {@code /api/push/connect} 加入安全匿名放行路径，
         * 使原生 {@code EventSource} 携带一次性短期 {@code ticket} 的握手请求不被提前拦截为 401，
         * 由 {@link PushTicketAuthenticationFilter} 与 {@link PushController} 完成单次票据校验或未授权 401 拒绝；
         * 而 {@code POST /api/push/tickets} 仍保持强制 Bearer 鉴权。
         */
        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(name = "com.chaos.security.config.ChaosSecurityProperties")
        static class PushSecurityConfiguration {

            @Bean
            @ConditionalOnMissingBean(name = "chaosPushSecurityPermitPostProcessor")
            static BeanPostProcessor chaosPushSecurityPermitPostProcessor() {
                return new BeanPostProcessor() {
                    @Override
                    public Object postProcessAfterInitialization(Object bean, String beanName) {
                        if (bean instanceof ChaosSecurityProperties securityProperties) {
                            Set<String> merged = new LinkedHashSet<>(Arrays.asList(securityProperties.getPermitAll()));
                            merged.add(SSE_CONNECT_PERMIT_PATH);
                            securityProperties.setPermitAll(merged.toArray(String[]::new));
                        }
                        return bean;
                    }
                };
            }
        }

        /**
         * 存在 Micrometer 时把当前实例的 SSE 连接数注册为 gauge（{@code chaos.push.connections}）。
         */
        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(name = "io.micrometer.core.instrument.binder.MeterBinder")
        static class PushMetricsConfiguration {

            @Bean
            @ConditionalOnMissingBean(name = "chaosPushConnectionsMeterBinder")
            MeterBinder chaosPushConnectionsMeterBinder(SseConnectionRegistry sseConnectionRegistry) {
                return registry -> Gauge.builder(ChaosMeterNames.PUSH_CONNECTIONS, sseConnectionRegistry,
                                SseConnectionRegistry::connectionCount)
                        .description("SSE connections held by this instance")
                        .register(registry);
            }
        }
    }

    /**
     * 注册客户端 IP 解析器，TraceFilter、限流等组件共享同一套可信代理规则。
     */
    @Bean
    @ConditionalOnMissingBean
    public ClientIpResolver clientIpResolver(ChaosWebProperties properties) {
        return new ClientIpResolver(properties.getForwarding().getTrustedProxies());
    }

    /**
     * 注册默认内存限流器。
     */
    @Bean
    @ConditionalOnMissingBean
    @UnsafeForProduction(value = InMemoryRateLimiter.class, message = "chaos-web: 生产环境不能使用 InMemoryRateLimiter，请引入 Redis/Redisson 限流实现")
    public RateLimiter rateLimiter(ChaosWebProperties properties) {
        return new InMemoryRateLimiter(properties.getRateLimit().getMaxLocalKeys());
    }

    /**
     * 注册默认限流 key 解析器。
     */
    @Bean
    @ConditionalOnMissingBean
    public RateLimitKeyResolver rateLimitKeyResolver(ClientIpResolver clientIpResolver) {
        return new DefaultRateLimitKeyResolver(clientIpResolver);
    }

    /**
     * 注册限流拦截器。
     */
    @Bean
    @ConditionalOnMissingBean
    public RateLimitInterceptor rateLimitInterceptor(
            ChaosWebProperties properties,
            RateLimiter rateLimiter,
            RateLimitKeyResolver keyResolver,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new RateLimitInterceptor(properties, rateLimiter, keyResolver, metricsProvider.getIfAvailable());
    }

    /**
     * 注册默认内存幂等存储。
     */
    @Bean
    @ConditionalOnMissingBean
    @UnsafeForProduction(value = InMemoryIdempotentRepository.class, message = "chaos-web: 生产环境不能使用 InMemoryIdempotentRepository，请引入 Redis/Redisson 幂等仓储")
    public IdempotentRepository idempotentRepository(ChaosWebProperties properties) {
        return new InMemoryIdempotentRepository(properties.getIdempotent().getMaxLocalKeys());
    }

    /**
     * 注册生产安全检查器。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosWebProductionSafetyChecker")
    public SmartInitializingSingleton chaosWebProductionSafetyChecker(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory) {
        return new ProductionSafetyEnforcer(environment, beanFactory);
    }

    /**
     * 兼容 1.0.0 无参签名（供编程式构造与二进制兼容门禁复用）。
     */
    public IdempotentKeyGenerator idempotentKeyGenerator() {
        return new DefaultIdempotentKeyGenerator();
    }

    /**
     * 注册默认幂等 key 生成器。
     */
    @Bean
    @ConditionalOnMissingBean
    public IdempotentKeyGenerator idempotentKeyGenerator(ChaosWebProperties properties) {
        return new DefaultIdempotentKeyGenerator(properties.getIdempotent().isIncludePayloadDigest());
    }

    /**
     * 开启载荷摘要幂等保护时注册有界请求体预读过滤器。
     */
    @Bean
    @ConditionalOnMissingBean(name = "idempotentPayloadCachingFilter")
    @ConditionalOnProperty(prefix = "chaos.web.idempotent", name = "include-payload-digest", havingValue = "true")
    public FilterRegistrationBean<IdempotentPayloadCachingFilter> idempotentPayloadCachingFilter(
            ChaosWebProperties properties) {
        FilterRegistrationBean<IdempotentPayloadCachingFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new IdempotentPayloadCachingFilter(properties));
        registration.setOrder(IDEMPOTENT_REPLAY_FILTER_ORDER - 1);
        return registration;
    }

    /**
     * 注册内存响应快照存储。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web.idempotent.replay", name = "enabled", havingValue = "true")
    @UnsafeForProduction(value = InMemoryIdempotentRecordStore.class,
            message = "chaos-web: 生产环境不能使用 InMemoryIdempotentRecordStore，"
                    + "快照只存在于单个实例上，重复请求打到其他实例会退化为 409；请引入 chaos-redis-starter")
    public IdempotentRecordStore idempotentRecordStore(ChaosWebProperties properties) {
        return new InMemoryIdempotentRecordStore(properties.getIdempotent().getReplay().getMaxLocalRecords());
    }

    /**
     * 注册幂等拦截器。
     */
    @Bean
    @ConditionalOnMissingBean
    public IdempotentInterceptor idempotentInterceptor(
            IdempotentRepository repository,
            IdempotentKeyGenerator keyGenerator,
            ChaosWebProperties properties,
            ObjectProvider<IdempotentRecordStore> recordStoreProvider,
            ObjectProvider<ErrorMessageResolver> messageResolverProvider,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new IdempotentInterceptor(
                repository,
                keyGenerator,
                properties,
                recordStoreProvider.getIfAvailable(),
                messageResolverProvider.getIfAvailable(),
                metricsProvider.getIfAvailable());
    }

    /**
     * 注册幂等响应快照采集过滤器（支持同步与 {@code ASYNC} 派发）。
     */
    @Bean
    @ConditionalOnBean(IdempotentRecordStore.class)
    @ConditionalOnProperty(prefix = "chaos.web.idempotent.replay", name = "enabled", havingValue = "true")
    public FilterRegistrationBean<IdempotentResponseReplayFilter> idempotentResponseReplayFilter(
            IdempotentRecordStore recordStore,
            ChaosWebProperties properties,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        FilterRegistrationBean<IdempotentResponseReplayFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(
                new IdempotentResponseReplayFilter(recordStore, properties, metricsProvider.getIfAvailable()));
        registration.setOrder(IDEMPOTENT_REPLAY_FILTER_ORDER);
        registration.setDispatcherTypes(
                jakarta.servlet.DispatcherType.REQUEST,
                jakarta.servlet.DispatcherType.ASYNC);
        return registration;
    }

    /**
     * 注册错误文案解析器。
     */
    @Bean
    @ConditionalOnMissingBean
    public ErrorMessageResolver chaosErrorMessageResolver(
            ChaosWebProperties properties,
            ObjectProvider<MessageSource> messageSourceProvider) {
        if (!properties.getI18n().isEnabled()) {
            return ErrorMessageResolver.none();
        }
        String configured = properties.getI18n().getDefaultLocale();
        Locale fixedLocale = configured.isEmpty() ? null : Locale.forLanguageTag(configured.replace('_', '-'));
        return new MessageSourceErrorMessageResolver(messageSourceProvider::getIfAvailable, fixedLocale);
    }

    /**
     * 注册 Web MVC 扩展配置。
     */
    @Bean
    @ConditionalOnMissingBean
    public ChaosWebMvcConfigurer chaosWebMvcConfigurer(
            RateLimitInterceptor rateLimitInterceptor,
            IdempotentInterceptor idempotentInterceptor,
            ChaosWebProperties properties) {
        return new ChaosWebMvcConfigurer(rateLimitInterceptor, idempotentInterceptor, properties);
    }

    /**
     * 注册 trace 过滤器。
     */
    @Bean
    @ConditionalOnProperty(prefix = "chaos.web", name = "trace-enabled", havingValue = "true", matchIfMissing = true)
    public FilterRegistrationBean<TraceFilter> traceFilter(
            @Value("${spring.application.name:application}") String appName,
            ChaosWebProperties properties,
            ClientIpResolver clientIpResolver,
            ObjectProvider<CurrentSpanProvider> currentSpanProvider) {
        CurrentSpanProvider spanProvider = currentSpanProvider.getIfUnique();
        FilterRegistrationBean<TraceFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new TraceFilter(
                appName,
                clientIpResolver,
                properties.getForwarding().isTrustIdentityHeaders(),
                properties.getForwarding().isTrustGrayHeader(),
                spanProvider
        ));
        registration.setOrder(spanProvider == null ? Ordered.HIGHEST_PRECEDENCE : TRACE_FILTER_ORDER_WITH_TRACING);
        return registration;
    }

    /**
     * 注册访问日志过滤器。
     */
    @Bean
    @ConditionalOnProperty(prefix = "chaos.web", name = "request-timing-enabled", havingValue = "true", matchIfMissing = true)
    public FilterRegistrationBean<AccessLogFilter> accessLogFilter(
            @Value("${spring.application.name:application}") String appName,
            @Value("${spring.profiles.active:default}") String environment) {
        FilterRegistrationBean<AccessLogFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new AccessLogFilter(appName, environment));
        registration.setOrder(Integer.MIN_VALUE + 10);
        return registration;
    }

    /**
     * 注册 XSS 防护过滤器。
     */
    @Bean
    @ConditionalOnProperty(prefix = "chaos.web", name = "xss-enabled", havingValue = "true")
    public FilterRegistrationBean<XssFilter> xssFilter(ChaosWebProperties properties) {
        FilterRegistrationBean<XssFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new XssFilter(properties.getXssExcludePaths()));
        registration.setOrder(Integer.MIN_VALUE + 20);
        return registration;
    }

    /**
     * Springdoc 幂等请求头集成。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({Operation.class, OperationCustomizer.class, Idempotent.class})
    static class OpenApiIdempotencyConfiguration {

        private static final String HEADER_LOCATION = "header";
        private static final String REQUEST_KEY_PATTERN = "^[!-~]{1,"
                + DefaultIdempotentKeyGenerator.MAX_REQUEST_KEY_LENGTH + "}$";

        /**
         * 为需要调用方提供幂等 key 的接口补充 OpenAPI 请求头参数。
         */
        @Bean
        @ConditionalOnMissingBean(name = "chaosIdempotencyOperationCustomizer")
        OperationCustomizer chaosIdempotencyOperationCustomizer() {
            return OpenApiIdempotencyConfiguration::customizeIdempotencyHeader;
        }

        private static Operation customizeIdempotencyHeader(Operation operation, HandlerMethod handlerMethod) {
            Idempotent annotation = handlerMethod.getMethodAnnotation(Idempotent.class);
            if (annotation == null || !annotation.key().isBlank() || hasDocumentedHeader(operation)) {
                return operation;
            }

            operation.addParametersItem(new Parameter()
                    .name(ChaosHeaders.IDEMPOTENCY_KEY)
                    .in(HEADER_LOCATION)
                    .required(annotation.requireKey())
                    .description("同一业务操作的首次请求与重试必须使用相同值；新的业务操作请更换。"
                            + "允许 1-128 个非空格可打印 ASCII 字符。")
                    .schema(new StringSchema()
                            .minLength(1)
                            .maxLength(DefaultIdempotentKeyGenerator.MAX_REQUEST_KEY_LENGTH)
                            .pattern(REQUEST_KEY_PATTERN)));
            return operation;
        }

        private static boolean hasDocumentedHeader(Operation operation) {
            return operation.getParameters() != null && operation.getParameters().stream()
                    .anyMatch(parameter -> HEADER_LOCATION.equals(parameter.getIn())
                            && ChaosHeaders.IDEMPOTENCY_KEY.equalsIgnoreCase(parameter.getName()));
        }
    }

    /**
     * Springdoc OAuth2 集成。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({OpenAPI.class, OpenApiCustomizer.class})
    @ConditionalOnProperty(prefix = "chaos.openapi.oauth2", name = "enabled", havingValue = "true")
    @EnableConfigurationProperties(ChaosOpenApiOAuth2Properties.class)
    static class OpenApiOAuth2Configuration {

        /**
         * 把配置的密码登录入口写入 OpenAPI，不包含 client id 或 client secret。
         */
        @Bean
        @ConditionalOnMissingBean(name = "chaosOAuth2OpenApiCustomizer")
        OpenApiCustomizer chaosOAuth2OpenApiCustomizer(ChaosOpenApiOAuth2Properties properties) {
            return openApi -> customizeOAuth2(openApi, properties);
        }

        /**
         * 将公开的客户端占位值和全部 scope 写入 Swagger UI，避免每次授权时重复填写或勾选。
         */
        @Bean
        static BeanPostProcessor chaosSwaggerUiOAuthBeanPostProcessor(
                ObjectProvider<ChaosOpenApiOAuth2Properties> propertiesProvider) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof SwaggerUiOAuthProperties swaggerUiOAuthProperties) {
                        ChaosOpenApiOAuth2Properties properties = propertiesProvider.getObject();
                        swaggerUiOAuthProperties.setClientId(properties.getClientId());
                        swaggerUiOAuthProperties.setClientSecret(properties.getClientSecret());
                        swaggerUiOAuthProperties.setScopes(new ArrayList<>(properties.getScopes().keySet()));
                    }
                    return bean;
                }
            };
        }

        private static void customizeOAuth2(OpenAPI openApi, ChaosOpenApiOAuth2Properties properties) {
            Components components = openApi.getComponents();
            if (components == null) {
                components = new Components();
                openApi.setComponents(components);
            }

            Scopes scopes = new Scopes();
            properties.getScopes().forEach(scopes::addString);
            ArrayList<String> requiredScopes = new ArrayList<>(properties.getScopes().keySet());
            for (var entry : properties.getSchemes().entrySet()) {
                ChaosOpenApiOAuth2Properties.Scheme configuredScheme = entry.getValue();
                SecurityScheme securityScheme = new SecurityScheme()
                        .type(SecurityScheme.Type.OAUTH2)
                        .description(configuredScheme.getDescription())
                        .flows(new OAuthFlows().password(new OAuthFlow()
                                .tokenUrl(resolveTokenUrl(properties.getTokenUrlBase(), configuredScheme.getTokenUrl()))
                                .scopes(scopes)));
                components.addSecuritySchemes(entry.getKey(), securityScheme);
                if (properties.isGlobalSecurityRequirement()) {
                    openApi.addSecurityItem(new SecurityRequirement()
                            .addList(entry.getKey(), requiredScopes));
                }
            }
        }

        private static String resolveTokenUrl(String tokenUrlBase, String configuredTokenUrl) {
            URI tokenUri = URI.create(configuredTokenUrl.trim());
            if (tokenUri.isAbsolute() || tokenUrlBase == null || tokenUrlBase.isBlank()) {
                return tokenUri.toString();
            }
            String normalizedBase = tokenUrlBase.trim().replaceFirst("/+$", "") + "/";
            String relativeTokenUrl = configuredTokenUrl.trim().replaceFirst("^/+", "");
            return URI.create(normalizedBase).resolve(relativeTokenUrl).toString();
        }
    }

    /**
     * Micrometer Tracing 集成。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.tracing.Tracer")
    static class MicrometerTracingConfiguration {

        /**
         * 从 Micrometer Tracer 读取当前 span，使框架 traceId 与 APM 保持一致。
         */
        @Bean
        @ConditionalOnBean(Tracer.class)
        @ConditionalOnMissingBean
        CurrentSpanProvider micrometerCurrentSpanProvider(Tracer tracer) {
            return () -> {
                Span span = tracer.currentSpan();
                if (span == null || span.context() == null) {
                    return Optional.empty();
                }
                return Optional.of(new CurrentSpanProvider.SpanIds(span.context().traceId(), span.context().spanId()));
            };
        }
    }

    /**
     * 注册 Jackson 大报文读取上限；未配置时不改变默认值。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosJacksonStreamConstraintsCustomizer")
    public Jackson2ObjectMapperBuilderCustomizer chaosJacksonStreamConstraintsCustomizer(
            ChaosWebProperties properties) {
        int maxStringLength = properties.getMaxStringLength();
        return builder -> {
            if (maxStringLength > 0) {
                builder.postConfigurer(mapper -> mapper.getFactory().setStreamReadConstraints(
                        StreamReadConstraints.builder().maxStringLength(maxStringLength).build()));
            }
        };
    }

    /**
     * 注册默认 OpenAPI 分组；只有配置了分组名称的服务才会注册。
     */
    @Bean
    @ConditionalOnClass(name = "org.springdoc.core.models.GroupedOpenApi")
    @ConditionalOnMissingBean(GroupedOpenApi.class)
    @ConditionalOnProperty(prefix = "chaos.web.open-api", name = "group")
    public GroupedOpenApi chaosOpenApiGroup(ChaosWebProperties properties) {
        return GroupedOpenApi.builder()
                .group(properties.getOpenApi().getGroup())
                .pathsToMatch(properties.getOpenApi().getPaths().toArray(String[]::new))
                .addOperationCustomizer(new ResultOperationCustomizer())
                .build();
    }
}
