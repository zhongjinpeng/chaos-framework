package com.chaos.autoconfigure.web;

import org.springframework.boot.jackson.autoconfigure.JacksonProperties;
import org.springframework.boot.jackson.autoconfigure.JsonFactoryBuilderCustomizer;
import tools.jackson.databind.module.SimpleModule;
import com.chaos.autoconfigure.support.EnumDictionaries;
import com.chaos.autoconfigure.support.ProductionSafetyEnforcer;
import com.chaos.autoconfigure.support.UnsafeForProduction;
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
import com.chaos.web.exception.ConventionErrorCodeHttpStatusMapper;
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
import com.chaos.web.openapi.ChaosSchemaPropertyCustomizer;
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
import com.chaos.web.xss.XssMode;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.customizers.PropertyCustomizer;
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
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.MessageSource;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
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
        "org.springframework.boot.micrometer.tracing.autoconfigure.MicrometerTracingAutoConfiguration",
        "org.springframework.boot.micrometer.tracing.brave.autoconfigure.BraveAutoConfiguration",
        "org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration"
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
     * 注册基于配置的约定式错误码到 HTTP 状态码映射器（{@code chaos.web.error-status.enabled=true} 时生效）。
     */
    @Bean
    @ConditionalOnMissingBean(ErrorCodeHttpStatusMapper.class)
    @ConditionalOnProperty(prefix = "chaos.web.error-status", name = "enabled", havingValue = "true")
    public ErrorCodeHttpStatusMapper conventionErrorCodeHttpStatusMapper(ChaosWebProperties properties) {
        ChaosWebProperties.ErrorStatus errorStatus = properties.getErrorStatus();
        Set<String> prefixes = new LinkedHashSet<>(errorStatus.getPrefixes());
        Map<String, HttpStatus> exactStatuses = resolveStatuses(
                "chaos.web.error-status.exact-statuses", errorStatus.getExactStatuses());
        Map<String, HttpStatus> suffixStatuses = resolveStatuses(
                "chaos.web.error-status.suffix-statuses", errorStatus.getSuffixStatuses());
        HttpStatus defaultStatus = resolveStatus(
                "chaos.web.error-status.default-status", errorStatus.getDefaultStatus());
        return new ConventionErrorCodeHttpStatusMapper(prefixes, exactStatuses, suffixStatuses, defaultStatus);
    }

    private static Map<String, HttpStatus> resolveStatuses(String propertyPath, Map<String, Integer> raw) {
        Map<String, HttpStatus> resolved = new LinkedHashMap<>();
        raw.forEach((key, statusCode) -> {
            if (key != null && !key.isBlank() && statusCode != null) {
                resolved.put(key.trim(), resolveStatus(propertyPath + "." + key, statusCode));
            }
        });
        return resolved;
    }

    private static HttpStatus resolveStatus(String propertyPath, int statusCode) {
        HttpStatus status = HttpStatus.resolve(statusCode);
        if (status == null || statusCode < 400 || statusCode > 599) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "错误码 HTTP 状态映射配置无效：" + propertyPath + "=" + statusCode,
                    propertyPath + " 必须配置为 400-599 之间的合法 HTTP 错误状态码",
                    "将 " + propertyPath + " 修改为标准 HTTP 4xx/5xx 状态码（如 400、403、404、409、413、503）"));
        }
        return status;
    }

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
    public ResultResponseBodyAdvice resultResponseBodyAdvice(ChaosWebProperties properties) {
        return new ResultResponseBodyAdvice(properties.getResponseWrapExcludePaths());
    }

    /** 可选的大整数 JSON 精度保护，不改变普通数量及计数。 */
    @Bean
    @ConditionalOnMissingBean(name = "chaosSafeLongCustomizer")
    public JsonMapperBuilderCustomizer chaosSafeLongCustomizer(ChaosWebProperties properties) {
        return builder -> {
            if (properties.safeLongSerializationEnabled()) {
                var serializer = new SafeLongSerializer();
                SimpleModule safeLong = new SimpleModule("chaos-safe-long");
                safeLong.addSerializer(Long.class, serializer);
                safeLong.addSerializer(Long.TYPE, serializer);
                builder.addModule(safeLong);
            }
        };
    }

    /**
     * 兼容 Jackson 3 默认开启的 {@code FAIL_ON_NULL_FOR_PRIMITIVES}：默认关闭以兼容既有 HTTP/JSON 契约，
     * 允许通过 {@code chaos.web.fail-on-null-for-primitives} 或
     * {@code spring.jackson.deserialization.fail-on-null-for-primitives} 显式覆盖。
     *
     * @since 4.3.0
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosJacksonPrimitiveNullCustomizer")
    public JsonMapperBuilderCustomizer chaosJacksonPrimitiveNullCustomizer(
            ChaosWebProperties properties, ObjectProvider<JacksonProperties> jacksonProperties) {
        return builder -> {
            Boolean explicitChaos = properties.getFailOnNullForPrimitives();
            if (explicitChaos != null) {
                builder.configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, explicitChaos);
                return;
            }
            JacksonProperties jackson = jacksonProperties.getIfAvailable();
            if (jackson != null
                    && jackson.getDeserialization().containsKey(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)) {
                return;
            }
            builder.disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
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
        return EnumDictionaries.create("chaos.web.dict.enums", properties.getDict().getEnums());
    }

    /**
     * 注册字典翻译 Jackson 模块：标注 {@code @Dict} 的字段在响应 JSON 中追加 {@code <字段名>Label}。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web.dict", name = "enabled", havingValue = "true", matchIfMissing = true)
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
        SseConnectionRegistry sseConnectionRegistry(
                PushRelay pushRelay,
                ChaosWebProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            ChaosWebProperties.Push push = properties.getPush();
            return new SseConnectionRegistry(
                    pushRelay,
                    push.getConnectionTimeout(),
                    push.getHeartbeatInterval(),
                    push.getMaxConnectionsPerUser(),
                    push.getMaxTotalConnections(),
                    metricsProvider.getIfAvailable());
        }

        /**
         * 在 Web 容器进入优雅停机等待（{@code WebServerGracefulShutdownLifecycle}，phase 为
         * {@code DEFAULT_PHASE - 1024}）之前主动完成全部活跃 {@code SseEmitter}，消除长连接导致的 30 秒停机阻塞。
         */
        @Bean
        @ConditionalOnMissingBean(name = "chaosSseGracefulShutdownLifecycle")
        SmartLifecycle chaosSseGracefulShutdownLifecycle(SseConnectionRegistry sseConnectionRegistry) {
            return new SmartLifecycle() {

                private volatile boolean running;

                @Override
                public void start() {
                    this.running = true;
                }

                @Override
                public void stop() {
                    this.running = false;
                    sseConnectionRegistry.close();
                }

                @Override
                public boolean isRunning() {
                    return this.running;
                }

                @Override
                public int getPhase() {
                    return SmartLifecycle.DEFAULT_PHASE;
                }
            };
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
     * 注册生产安全检查器（实现 {@link SmartInitializingSingleton}）。
     */
    @Bean
    @ConditionalOnMissingBean(ProductionSafetyEnforcer.class)
    public ProductionSafetyEnforcer chaosWebProductionSafetyChecker(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory) {
        return requireInitializer(new ProductionSafetyEnforcer(environment, beanFactory));
    }

    private static ProductionSafetyEnforcer requireInitializer(ProductionSafetyEnforcer enforcer) {
        SmartInitializingSingleton initializer = enforcer;
        return (ProductionSafetyEnforcer) initializer;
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
    @ConditionalOnMissingBean(name = "idempotentResponseReplayFilter")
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
    @ConditionalOnMissingBean(name = "traceFilter")
    @ConditionalOnProperty(prefix = "chaos.web", name = "trace-enabled", havingValue = "true", matchIfMissing = true)
    public FilterRegistrationBean<TraceFilter> traceFilter(
            @Value("${spring.application.name:application}") String appName,
            ChaosWebProperties properties,
            ClientIpResolver clientIpResolver,
            ObjectProvider<CurrentSpanProvider> currentSpanProvider) {
        CurrentSpanProvider spanProvider = currentSpanProvider.getIfUnique();
        FilterRegistrationBean<TraceFilter> registration = new FilterRegistrationBean<>();
        TraceFilter traceFilter = new TraceFilter(
                appName,
                clientIpResolver,
                properties.getForwarding().isTrustIdentityHeaders(),
                properties.getForwarding().isTrustGrayHeader(),
                spanProvider
        );
        traceFilter.setTrustBaggageHeaders(properties.getForwarding().isTrustBaggageHeaders());
        registration.setFilter(traceFilter);
        registration.setOrder(spanProvider == null ? Ordered.HIGHEST_PRECEDENCE : TRACE_FILTER_ORDER_WITH_TRACING);
        // 异步接口在 ASYNC 再派发阶段写出响应，需要恢复首次派发的上下文
        registration.setDispatcherTypes(jakarta.servlet.DispatcherType.REQUEST, jakarta.servlet.DispatcherType.ASYNC);
        return registration;
    }

    /**
     * 注册访问日志过滤器。
     */
    @Bean
    @ConditionalOnMissingBean(name = "accessLogFilter")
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
    @ConditionalOnMissingBean(name = "xssFilter")
    @ConditionalOnProperty(prefix = "chaos.web", name = "xss-enabled", havingValue = "true")
    public FilterRegistrationBean<XssFilter> xssFilter(ChaosWebProperties properties) {
        if (properties.getXssMode() == XssMode.REJECT) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "Servlet 服务不支持 chaos.web.xss-mode=reject",
                    "Servlet 栈的 XSS 过滤器只实现输入转义（escape）；reject 由 WebFlux 栈实现",
                    "删除 chaos.web.xss-mode 或改为 escape；只需要安全响应头时使用 Spring Security 的 headers 配置"));
        }
        FilterRegistrationBean<XssFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new XssFilter(properties.getXssExcludePaths()));
        registration.setOrder(Integer.MIN_VALUE + 20);
        return registration;
    }

    /**
     * Springdoc 统一响应包装、幂等请求头及 {@code @Sensitive}/{@code @Dict} Schema 增强集成。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            Operation.class,
            OperationCustomizer.class,
            PropertyCustomizer.class,
            Idempotent.class,
            ResultOperationCustomizer.class,
            ChaosSchemaPropertyCustomizer.class
    })
    static class OpenApiIdempotencyConfiguration {

        private static final String HEADER_LOCATION = "header";
        private static final String REQUEST_KEY_PATTERN = "^[!-~]{1,"
                + DefaultIdempotentKeyGenerator.MAX_REQUEST_KEY_LENGTH + "}$";

        /**
         * 全局注册 {@link ResultOperationCustomizer}，确保默认 {@code /v3/api-docs} 与所有分组文档统一生效；
         * 当 {@code chaos.web.response-wrap-enabled=false} 时自动跳过包装。
         */
        @Bean
        @ConditionalOnMissingBean(ResultOperationCustomizer.class)
        @ConditionalOnProperty(prefix = "chaos.web", name = "response-wrap-enabled", havingValue = "true", matchIfMissing = true)
        ResultOperationCustomizer chaosResultOperationCustomizer() {
            return new ResultOperationCustomizer();
        }

        /**
         * 为标注 {@code @Sensitive} 与 {@code @Dict} 的属性补充 OpenAPI Schema 描述与扩展说明。
         */
        @Bean
        @ConditionalOnMissingBean(ChaosSchemaPropertyCustomizer.class)
        PropertyCustomizer chaosSchemaPropertyCustomizer() {
            return new ChaosSchemaPropertyCustomizer();
        }

        /**
         * 为需要调用方提供幂等 key 的接口补充 OpenAPI 请求头参数。
         */
        @Bean
        @ConditionalOnMissingBean(name = "chaosIdempotencyOperationCustomizer")
        OperationCustomizer chaosIdempotencyOperationCustomizer(ChaosWebProperties properties) {
            String headerName = properties.getIdempotent().getHeaderName();
            return (operation, handlerMethod) -> customizeIdempotencyHeader(operation, handlerMethod, headerName);
        }

        private static Operation customizeIdempotencyHeader(
                Operation operation, HandlerMethod handlerMethod, String headerName) {
            Idempotent annotation = handlerMethod.getMethodAnnotation(Idempotent.class);
            if (annotation == null || !annotation.key().isBlank() || hasDocumentedHeader(operation, headerName)) {
                return operation;
            }

            operation.addParametersItem(new Parameter()
                    .name(headerName)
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

        private static boolean hasDocumentedHeader(Operation operation, String headerName) {
            return operation.getParameters() != null && operation.getParameters().stream()
                    .anyMatch(parameter -> HEADER_LOCATION.equals(parameter.getIn())
                            && headerName.equalsIgnoreCase(parameter.getName()));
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
            return openApi -> OpenApiOAuth2Customizers.customizeOAuth2(openApi, properties);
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
                        OpenApiOAuth2Customizers.applySwaggerUiDefaults(
                                swaggerUiOAuthProperties, propertiesProvider.getObject());
                    }
                    return bean;
                }
            };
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
     *
     * <p>Jackson 3 的读取约束挂在不可变的流工厂上，只能在工厂构建阶段整体设置。为不覆盖
     * {@code spring.jackson.factory.constraints.read.*} 的其它项，这里以 Boot 的同组配置为基础，只替换
     * 字符串长度上限。未声明顺序，排在 Boot 标准定制器（order=0）之后执行。</p>
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosJacksonStreamConstraintsCustomizer")
    public JsonFactoryBuilderCustomizer chaosJacksonStreamConstraintsCustomizer(
            ChaosWebProperties properties, ObjectProvider<JacksonProperties> jacksonProperties) {
        int maxStringLength = properties.getMaxStringLength();
        return builder -> {
            if (maxStringLength > 0) {
                StreamReadConstraints.Builder constraints = StreamReadConstraints.builder();
                JacksonProperties jackson = jacksonProperties.getIfAvailable();
                if (jackson != null) {
                    JacksonProperties.Factory.Constraints.Read read = jackson.getFactory().getConstraints().getRead();
                    constraints.maxNestingDepth(read.getMaxNestingDepth())
                            .maxDocumentLength(read.getMaxDocumentLength())
                            .maxTokenCount(read.getMaxTokenCount())
                            .maxNumberLength(read.getMaxNumberLength())
                            .maxNameLength(read.getMaxNameLength());
                }
                builder.streamReadConstraints(constraints.maxStringLength(maxStringLength).build());
            }
        };
    }

    /**
     * 注册默认 OpenAPI 分组；只有配置了分组名称的服务才会注册。
     *
     * <p>{@link ResultOperationCustomizer} 已作为全局 {@code GlobalOperationCustomizer} Bean 注册，
     * 分组内无需重复挂载，避免双层嵌套以及确保 {@code chaos.web.response-wrap-enabled=false} 时一致跳过包装。</p>
     */
    @Bean
    @ConditionalOnClass(name = "org.springdoc.core.models.GroupedOpenApi")
    @ConditionalOnMissingBean(GroupedOpenApi.class)
    @ConditionalOnProperty(prefix = "chaos.web.open-api", name = "group")
    public GroupedOpenApi chaosOpenApiGroup(ChaosWebProperties properties) {
        java.util.List<String> configuredPaths = properties.getOpenApi().getPaths();
        String[] pathsToMatch = (configuredPaths == null || configuredPaths.isEmpty())
                ? new String[]{"/**"}
                : configuredPaths.toArray(String[]::new);
        return GroupedOpenApi.builder()
                .group(properties.getOpenApi().getGroup())
                .pathsToMatch(pathsToMatch)
                .build();
    }
}
