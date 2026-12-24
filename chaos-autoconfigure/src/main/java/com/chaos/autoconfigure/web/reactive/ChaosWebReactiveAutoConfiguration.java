package com.chaos.autoconfigure.web.reactive;

import com.chaos.web.reactive.exception.ConventionReactiveErrorStatusResolver;
import tools.jackson.databind.json.JsonMapper;
import com.chaos.autoconfigure.cloud.ChaosCloudProperties;
import com.chaos.autoconfigure.cloud.ChaosResilienceProperties;
import com.chaos.autoconfigure.security.ChaosResourceServerProperties;
import com.chaos.autoconfigure.support.ConditionalOnMode;
import com.chaos.autoconfigure.support.EnumDictionaries;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.autoconfigure.support.ProductionSafetyEnforcer;
import com.chaos.autoconfigure.support.ServiceTokenSettings;
import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.autoconfigure.web.ChaosOpenApiOAuth2Properties;
import com.chaos.autoconfigure.web.OpenApiOAuth2Customizers;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.dict.CompositeDictionaryProvider;
import com.chaos.core.dict.DictionaryProvider;
import com.chaos.core.dict.EnumDictionaryProvider;
import com.chaos.core.idempotent.IdempotentRecordStore;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.core.idempotent.support.InMemoryIdempotentRecordStore;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.net.ForwardedClientIpResolver;
import com.chaos.core.push.InMemoryPushTicketStore;
import com.chaos.core.push.LocalPushRelay;
import com.chaos.core.push.PushRelay;
import com.chaos.core.push.PushTicketStore;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.core.resilience.ResilienceRegistry;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.signature.ApiCredentialProvider;
import com.chaos.security.api.signature.ApiSignatureVerifier;
import com.chaos.security.api.signature.InMemoryNonceStore;
import com.chaos.security.api.signature.NonceStore;
import com.chaos.security.api.signature.StaticApiCredentialProvider;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.NoopJwtRevocationService;
import com.chaos.web.reactive.client.ReactiveClientCredentialsTokenProvider;
import com.chaos.web.reactive.client.ReactiveResilienceExchangeFilterFunction;
import com.chaos.web.reactive.client.ReactiveServiceTokenExchangeFilterFunction;
import com.chaos.web.reactive.client.ReactiveServiceTokenProvider;
import com.chaos.web.reactive.client.ReactiveTraceExchangeFilterFunction;
import com.chaos.web.reactive.client.RelayedBearerToken;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import com.chaos.web.reactive.config.ReactiveApiSignatureProperties;
import com.chaos.web.reactive.dict.DictJacksonJsonEncoder;
import com.chaos.web.reactive.dict.ReactiveDictionaryController;
import com.chaos.web.reactive.exception.ReactiveGlobalExceptionHandler;
import com.chaos.web.reactive.filter.ReactiveAccessLogWebFilter;
import com.chaos.web.reactive.filter.ReactiveMdcContextPropagation;
import com.chaos.web.reactive.filter.ReactiveTraceWebFilter;
import com.chaos.web.reactive.idempotent.IdempotentRepositoryReactiveAdapter;
import com.chaos.web.reactive.idempotent.InMemoryReactiveIdempotentRepository;
import com.chaos.web.reactive.idempotent.ReactiveIdempotentRepository;
import com.chaos.web.reactive.idempotent.ReactiveIdempotentWebFilter;
import com.chaos.web.reactive.idempotent.RedisReactiveIdempotentRepository;
import com.chaos.web.reactive.jackson.ReactiveJacksonCustomizer;
import com.chaos.web.reactive.openapi.ReactiveResultOperationCustomizer;
import com.chaos.web.reactive.openapi.ReactiveSchemaPropertyCustomizer;
import com.chaos.web.reactive.push.ReactivePushController;
import com.chaos.web.reactive.push.ReactivePushReplayHandler;
import com.chaos.web.reactive.push.ReactivePushService;
import com.chaos.web.reactive.push.ReactivePushTicketWebFilter;
import com.chaos.web.reactive.push.ReactiveSseConnectionRegistry;
import com.chaos.web.reactive.ratelimit.InMemoryReactiveRateLimiter;
import com.chaos.web.reactive.ratelimit.RateLimiterReactiveAdapter;
import com.chaos.web.reactive.ratelimit.HandlerMethodRateLimitRouteResolver;
import com.chaos.web.reactive.ratelimit.ReactiveRateLimitRouteResolver;
import com.chaos.web.reactive.ratelimit.ReactiveRateLimitWebFilter;
import org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.reactive.function.server.support.RouterFunctionMapping;
import com.chaos.web.reactive.ratelimit.ReactiveRateLimiter;
import com.chaos.web.reactive.ratelimit.RedisReactiveRateLimiter;
import com.chaos.web.reactive.result.ReactiveResultHandler;
import com.chaos.web.reactive.security.ReactiveApiSignatureWebFilter;
import com.chaos.web.reactive.security.ReactiveBearerAuthenticationWebFilter;
import com.chaos.web.reactive.security.ReactiveResourceServerSettings;
import com.chaos.web.reactive.security.ReactiveResourceServerSupport;
import com.chaos.web.reactive.xss.ReactiveSecurityWebFilter;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import java.lang.annotation.Annotation;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.customizers.PropertyCustomizer;
import org.springdoc.core.properties.SwaggerUiOAuthProperties;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.jackson.autoconfigure.JacksonProperties;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webclient.WebClientCustomizer;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.MessageSource;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ReactiveAdapterRegistry;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.codec.ServerCodecConfigurer;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.introspection.SpringReactiveOpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import org.springframework.web.reactive.DispatcherHandler;
import org.springframework.web.reactive.accept.RequestedContentTypeResolver;
import org.springframework.web.reactive.config.WebFluxConfigurer;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * WebFlux 响应式业务栈自动装配。
 *
 * <p>仅在响应式 Web 应用且非 Spring Cloud Gateway 进程中启用（网关已有独立的安全、限流与降级过滤器链），
 * 为业务微服务提供统一 {@code ApiResult} 包装、全局异常处理（含国际化）、Trace/MDC/身份/灰度传播、访问日志、
 * Jackson {@code @Sensitive}/{@code SafeLong}/{@code JavaTime} 定制、SpringDoc OpenAPI 集成、
 * 响应式 Bearer 资源服务器认证（含启动期快速失败诊断）、分布式限流与幂等（同时兼容 Reactive Redis 与
 * {@code chaos-redis-starter} Redisson）、安全响应头及 {@code @LoadBalanced WebClient.Builder} 出站治理。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(
        afterName = {
                "org.springframework.boot.data.redis.autoconfigure.DataRedisReactiveAutoConfiguration",
                "com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration",
                "com.chaos.autoconfigure.security.redis.ChaosSecurityRedisAutoConfiguration",
                "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration",
                "org.springframework.boot.webflux.autoconfigure.WebFluxAutoConfiguration",
                "org.springframework.boot.webclient.autoconfigure.WebClientAutoConfiguration"
        },
        beforeName = {
                "org.springframework.cloud.client.loadbalancer.reactive.LoadBalancerBeanPostProcessorAutoConfiguration",
                // 标准键 spring.security.oauth2.resourceserver.* 由本类组装解码器，先于 Boot 的响应式资源服务器装配。
                "org.springframework.boot.security.oauth2.server.resource.autoconfigure.reactive.ReactiveOAuth2ResourceServerAutoConfiguration"
        })
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnClass(value = DispatcherHandler.class, name = "com.chaos.web.reactive.config.ChaosWebReactiveProperties")
@ConditionalOnMissingClass("org.springframework.cloud.gateway.filter.GlobalFilter")
@EnableConfigurationProperties(ChaosWebReactiveProperties.class)
public class ChaosWebReactiveAutoConfiguration {

    /**
     * 注册 WebFlux 统一全局异常处理器，惰性注入应用 {@link MessageSource} 以支持错误码与自定义 key 国际化。
     */
    @Bean
    @ConditionalOnMissingBean
    public ReactiveGlobalExceptionHandler reactiveGlobalExceptionHandler(
            ObjectProvider<MessageSource> messageSourceProvider,
            ChaosWebReactiveProperties properties) {
        ReactiveGlobalExceptionHandler handler =
                new ReactiveGlobalExceptionHandler(messageSourceProvider::getIfAvailable);
        ChaosWebReactiveProperties.ErrorStatus errorStatus = properties.getErrorStatus();
        if (errorStatus.isEnabled()) {
            // 与 Servlet 栈读取同一组 chaos.web.error-status.*，同一个错误码在两种技术栈返回相同的 HTTP 状态码。
            handler.setStatusResolver(new ConventionReactiveErrorStatusResolver(
                    errorStatus.getPrefixes(), errorStatus.getExactStatuses(), errorStatus.getSuffixStatuses(),
                    errorStatus.getDefaultStatus()));
        }
        return handler;
    }

    /**
     * 存在 Jackson 时注册响应式 {@code @Sensitive} 脱敏、{@code SafeLong}、ISO 日期与原生类型 null 兼容定制。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            ObjectMapper.class,
            JsonMapperBuilderCustomizer.class,
            JacksonProperties.class,
            ReactiveJacksonCustomizer.class
    })
    static class ReactiveJacksonConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "chaosReactiveJacksonCustomizer")
        JsonMapperBuilderCustomizer chaosReactiveJacksonCustomizer(ChaosWebReactiveProperties properties) {
            return new ReactiveJacksonCustomizer(properties.safeLongSerializationEnabled());
        }

        @Bean
        @ConditionalOnMissingBean(name = "chaosReactiveJacksonPrimitiveNullCustomizer")
        JsonMapperBuilderCustomizer chaosReactiveJacksonPrimitiveNullCustomizer(
                ChaosWebReactiveProperties properties, ObjectProvider<JacksonProperties> jacksonProperties) {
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
    }

    /**
     * 字典翻译与字典查询接口。只替换服务端 JSON 编码器，{@code WebClient} 请求体不追加 Label 字段。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({ObjectMapper.class, DictJacksonJsonEncoder.class})
    static class ReactiveDictConfiguration {

        @Bean
        @ConditionalOnMissingBean
        EnumDictionaryProvider reactiveEnumDictionaryProvider(ChaosWebReactiveProperties properties) {
            return EnumDictionaries.create("chaos.web.dict.enums", properties.getDict().getEnums());
        }

        @Bean
        @ConditionalOnBean(JsonMapper.class)
        @ConditionalOnProperty(prefix = "chaos.web.dict", name = "enabled", havingValue = "true",
                matchIfMissing = true)
        WebFluxConfigurer chaosReactiveDictWebFluxConfigurer(
                JsonMapper jsonMapper, ObjectProvider<DictionaryProvider> dictionaryProviders) {
            return new WebFluxConfigurer() {
                @Override
                public void configureHttpMessageCodecs(ServerCodecConfigurer configurer) {
                    List<DictionaryProvider> providers = dictionaryProviders.orderedStream().toList();
                    boolean mayBlock = !providers.stream().allMatch(EnumDictionaryProvider.class::isInstance);
                    configurer.defaultCodecs().jacksonJsonEncoder(new DictJacksonJsonEncoder(
                            jsonMapper, new CompositeDictionaryProvider(providers), mayBlock));
                }
            };
        }

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnProperty(prefix = "chaos.web.dict", name = "endpoint-enabled", havingValue = "true")
        ReactiveDictionaryController reactiveDictionaryController(
                ObjectProvider<DictionaryProvider> dictionaryProviders) {
            return new ReactiveDictionaryController(
                    new CompositeDictionaryProvider(dictionaryProviders.orderedStream().toList()));
        }
    }

    /**
     * 存在 SpringDoc 时注册响应式 {@code ApiResult} 响应解包/包装、{@code @Idempotent} 请求头及
     * {@code @Sensitive}/{@code @Dict} 属性 Schema 定制器。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            Operation.class,
            OperationCustomizer.class,
            PropertyCustomizer.class,
            ReactiveResultOperationCustomizer.class,
            ReactiveSchemaPropertyCustomizer.class
    })
    static class ReactiveOpenApiConfiguration {

        @Bean
        @ConditionalOnMissingBean(ReactiveResultOperationCustomizer.class)
        ReactiveResultOperationCustomizer chaosReactiveResultOperationCustomizer(
                ChaosWebReactiveProperties properties) {
            return new ReactiveResultOperationCustomizer(
                    properties.isResponseWrapEnabled(),
                    properties.getIdempotent().getHeaderName());
        }

        @Bean
        @ConditionalOnMissingBean(ReactiveSchemaPropertyCustomizer.class)
        PropertyCustomizer chaosReactiveSchemaPropertyCustomizer() {
            return new ReactiveSchemaPropertyCustomizer();
        }
    }

    /**
     * 存在 SpringDoc 且显式开启 {@code chaos.openapi.oauth2.enabled=true} 时注册 OAuth2 {@code SecurityScheme}。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({OpenAPI.class, OpenApiCustomizer.class})
    @ConditionalOnProperty(prefix = "chaos.openapi.oauth2", name = "enabled", havingValue = "true")
    @EnableConfigurationProperties(ChaosOpenApiOAuth2Properties.class)
    static class ReactiveOpenApiOAuth2Configuration {

        @Bean
        @ConditionalOnMissingBean(name = "chaosOAuth2OpenApiCustomizer")
        OpenApiCustomizer chaosOAuth2OpenApiCustomizer(ChaosOpenApiOAuth2Properties properties) {
            return openApi -> OpenApiOAuth2Customizers.customizeOAuth2(openApi, properties);
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(SwaggerUiOAuthProperties.class)
        static class ReactiveSwaggerUiOAuthConfiguration {

            @Bean
            static BeanPostProcessor chaosReactiveSwaggerUiOAuthBeanPostProcessor(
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
    }

    /**
     * 注册 WebFlux 统一 {@code ApiResult} 响应包装处理器。
     */
    @Bean
    @ConditionalOnMissingBean(ReactiveResultHandler.class)
    @ConditionalOnBean({ServerCodecConfigurer.class, RequestedContentTypeResolver.class})
    @ConditionalOnProperty(prefix = "chaos.web", name = "response-wrap-enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveResultHandler chaosReactiveResultHandler(
            ServerCodecConfigurer codecConfigurer,
            RequestedContentTypeResolver contentTypeResolver,
            ObjectProvider<ReactiveAdapterRegistry> adapterRegistryProvider,
            ChaosWebReactiveProperties properties) {
        return new ReactiveResultHandler(
                codecConfigurer.getWriters(),
                contentTypeResolver,
                adapterRegistryProvider.getIfAvailable(ReactiveAdapterRegistry::getSharedInstance),
                properties.getResponseWrapExcludePaths());
    }

    /**
     * 注册响应式 Trace、灰度标签与 MDC 桥接过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web", name = "trace-enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveTraceWebFilter reactiveTraceWebFilter(
            @Value("${spring.application.name:application}") String applicationName,
            ChaosWebReactiveProperties properties) {
        ChaosWebReactiveProperties.Forwarding forwarding = properties.getForwarding();
        ReactiveTraceWebFilter filter = new ReactiveTraceWebFilter(
                applicationName,
                new ForwardedClientIpResolver(forwarding.getTrustedProxies()),
                forwarding.isTrustIdentityHeaders(),
                forwarding.isTrustGrayHeader());
        filter.setTrustBaggageHeaders(forwarding.isTrustBaggageHeaders());
        return filter;
    }

    /**
     * 跨线程 MDC 传播：存在 Micrometer Context Propagation 时注册 MDC {@code ThreadLocalAccessor}，
     * 并在应用未显式设置 {@code spring.reactor.context-propagation} 时开启 Reactor 自动上下文传播，
     * 使 {@code Mono.fromFuture}、第三方客户端回调等非 Reactor 线程上的日志同样带有 trace/租户/用户字段。
     * 应用设置为 {@code limited} 时尊重其选择，只注册访问器；设置为 {@code auto} 时由 Spring Boot 开启。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.context.ContextRegistry")
    @ConditionalOnProperty(prefix = "chaos.web", name = "trace-enabled", havingValue = "true", matchIfMissing = true)
    static class ReactiveMdcContextPropagationConfiguration {

        static final String REACTOR_CONTEXT_PROPAGATION_PROPERTY = "spring.reactor.context-propagation";

        @Bean
        @ConditionalOnMissingBean(name = "chaosReactiveMdcContextPropagation")
        InitializingBean chaosReactiveMdcContextPropagation(Environment environment) {
            return () -> {
                if (environment.containsProperty(REACTOR_CONTEXT_PROPAGATION_PROPERTY)) {
                    ReactiveMdcContextPropagation.registerAccessor();
                } else {
                    ReactiveMdcContextPropagation.install();
                }
            };
        }
    }

    /**
     * 注册响应式结构化访问与耗时日志过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web", name = "request-timing-enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveAccessLogWebFilter reactiveAccessLogWebFilter(
            @Value("${spring.application.name:application}") String applicationName,
            @Value("${spring.profiles.active:default}") String environment) {
        return new ReactiveAccessLogWebFilter(applicationName, environment);
    }

    /**
     * 注册响应式安全响应头与 XSS 拦截过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web", name = "xss-enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveSecurityWebFilter reactiveSecurityWebFilter(ChaosWebReactiveProperties properties) {
        return new ReactiveSecurityWebFilter(properties.effectiveXssMode());
    }

    /**
     * 存在 {@link ReactiveStringRedisTemplate} 时优先注册基于原生响应式 Redis Lua 的分布式限流与幂等实现。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(ReactiveStringRedisTemplate.class)
    static class RedisReactiveStoreConfiguration {

        @Bean
        @ConditionalOnBean(ReactiveStringRedisTemplate.class)
        @ConditionalOnMissingBean(ReactiveRateLimiter.class)
        public ReactiveRateLimiter redisReactiveRateLimiter(
                ReactiveStringRedisTemplate redisTemplate,
                ChaosWebReactiveProperties properties) {
            return new RedisReactiveRateLimiter(redisTemplate, properties.getRateLimit().getKeyPrefix());
        }

        @Bean
        @ConditionalOnBean(ReactiveStringRedisTemplate.class)
        @ConditionalOnMissingBean(ReactiveIdempotentRepository.class)
        public ReactiveIdempotentRepository redisReactiveIdempotentRepository(
                ReactiveStringRedisTemplate redisTemplate,
                ChaosWebReactiveProperties properties) {
            return new RedisReactiveIdempotentRepository(redisTemplate, properties.getIdempotent().getKeyPrefix());
        }
    }

    /**
     * 存在 {@code chaos-redis-starter} 等提供的标准 {@link RateLimiter} / {@link IdempotentRepository} 时，
     * 通过弹性线程池桥接适配为响应式端口，使 WebFlux 服务无需额外引入 {@code spring-boot-starter-data-redis-reactive}
     * 即可在生产模式下开箱即用。
     */
    @Configuration(proxyBeanMethods = false)
    static class CoreDistributedStoreAdapterConfiguration {

        @Bean
        @ConditionalOnBean(RateLimiter.class)
        @ConditionalOnMissingBean(ReactiveRateLimiter.class)
        public ReactiveRateLimiter coreReactiveRateLimiter(RateLimiter rateLimiter) {
            Scheduler scheduler = rateLimiter instanceof InMemoryRateLimiter
                    ? Schedulers.immediate()
                    : Schedulers.boundedElastic();
            return new RateLimiterReactiveAdapter(rateLimiter, scheduler);
        }

        @Bean
        @ConditionalOnBean(IdempotentRepository.class)
        @ConditionalOnMissingBean(ReactiveIdempotentRepository.class)
        public ReactiveIdempotentRepository coreReactiveIdempotentRepository(IdempotentRepository repository) {
            return new IdempotentRepositoryReactiveAdapter(repository);
        }
    }

    /**
     * 注册内存响应式限流器（无任何分布式限流存储时兜底，生产环境触发安全拦截）。
     */
    @Bean
    @ConditionalOnMissingBean(ReactiveRateLimiter.class)
    @ConditionalOnProperty(prefix = "chaos.web.rate-limit", name = "enabled", havingValue = "true", matchIfMissing = true)
    @UnsafeForProduction(value = InMemoryReactiveRateLimiter.class,
            message = "chaos-web-reactive: 生产环境不能使用 InMemoryReactiveRateLimiter，请引入 chaos-redis-starter 或 spring-boot-starter-data-redis-reactive")
    public ReactiveRateLimiter inMemoryReactiveRateLimiter(ChaosWebReactiveProperties properties) {
        return new InMemoryReactiveRateLimiter(properties.getRateLimit().getMaxLocalKeys());
    }

    /**
     * 注册响应式限流过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web.rate-limit", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveRateLimitWebFilter reactiveRateLimitWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveRateLimiter rateLimiter,
            ObjectProvider<ChaosMetrics> metricsProvider,
            ObjectProvider<MessageSource> messageSourceProvider,
            ObjectProvider<ReactiveRateLimitRouteResolver> routeResolverProvider,
            ObjectProvider<RequestMappingHandlerMapping> handlerMappings,
            ObjectProvider<RouterFunctionMapping> routerFunctionMappings) {
        // 默认按命中的处理方法 / 函数式路由模式 / 路径模板计数；按原始路径计数会被路径变量绕过。映射列表首次使用时解析并缓存
        ReactiveRateLimitRouteResolver routeResolver = routeResolverProvider.getIfAvailable(
                () -> new HandlerMethodRateLimitRouteResolver(() -> handlerMappings.orderedStream().toList(),
                        () -> routerFunctionMappings.orderedStream().toList()));
        return new ReactiveRateLimitWebFilter(
                properties, rateLimiter, metricsProvider.getIfAvailable(), messageSourceProvider.getIfAvailable(),
                routeResolver);
    }

    /**
     * 注册内存响应式幂等仓储（无任何分布式幂等存储时兜底，生产环境触发安全拦截）。
     */
    @Bean
    @ConditionalOnMissingBean(ReactiveIdempotentRepository.class)
    @ConditionalOnProperty(prefix = "chaos.web.idempotent", name = "enabled", havingValue = "true", matchIfMissing = true)
    @UnsafeForProduction(value = InMemoryReactiveIdempotentRepository.class,
            message = "chaos-web-reactive: 生产环境不能使用 InMemoryReactiveIdempotentRepository，请引入 chaos-redis-starter 或 spring-boot-starter-data-redis-reactive")
    public ReactiveIdempotentRepository inMemoryReactiveIdempotentRepository(ChaosWebReactiveProperties properties) {
        return new InMemoryReactiveIdempotentRepository(properties.getIdempotent().getMaxLocalKeys());
    }

    /**
     * 内存响应快照存储，仅用于开发；引入 chaos-redis-starter 后使用 Redis 实现。
     */
    @Bean
    @ConditionalOnMissingBean(IdempotentRecordStore.class)
    @ConditionalOnProperty(prefix = "chaos.web.idempotent.replay", name = "enabled", havingValue = "true")
    @UnsafeForProduction(value = InMemoryIdempotentRecordStore.class,
            message = "chaos-web-reactive: 生产环境不能使用 InMemoryIdempotentRecordStore，"
                    + "重复请求打到其他实例会退化为 409；请引入 chaos-redis-starter")
    public IdempotentRecordStore reactiveIdempotentRecordStore(ChaosWebReactiveProperties properties) {
        return new InMemoryIdempotentRecordStore(properties.getIdempotent().getReplay().getMaxLocalRecords());
    }

    /**
     * 注册响应式幂等校验过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web.idempotent", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveIdempotentWebFilter reactiveIdempotentWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveIdempotentRepository repository,
            ObjectProvider<ChaosMetrics> metricsProvider,
            ObjectProvider<MessageSource> messageSourceProvider,
            ObjectProvider<IdempotentRecordStore> recordStoreProvider,
            ObjectProvider<RequestMappingHandlerMapping> handlerMappings) {
        ReactiveIdempotentWebFilter filter = new ReactiveIdempotentWebFilter(
                properties,
                repository,
                metricsProvider.getIfAvailable(),
                messageSourceProvider.getIfAvailable(),
                properties.getIdempotent().getReplay().isEnabled() ? recordStoreProvider.getIfAvailable() : null);
        // 解析命中的控制器方法，让 @Idempotent(requireKey / key) 在运行时生效，而不只是出现在接口文档里。
        HandlerMethodRateLimitRouteResolver handlerResolver =
                new HandlerMethodRateLimitRouteResolver(() -> handlerMappings.orderedStream().toList());
        filter.setHandlerMethodResolver(handlerResolver::resolveHandlerMethod);
        return filter;
    }

    /**
     * 响应式资源服务器 Bearer 认证自动装配（{@code chaos.security.enabled}，默认开启）。
     *
     * <p>令牌地址与凭据读 Spring Boot 标准的 {@code spring.security.oauth2.resourceserver.*}，
     * 令牌模式、撤销检查、时钟偏差与内省缓存读 {@code chaos.security.token.*}，与 Servlet 资源服务和网关一致。</p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            LoginUser.class,
            JwtRevocationService.class,
            ReactiveJwtDecoder.class,
            ReactiveOpaqueTokenIntrospector.class
    })
    @ConditionalOnProperty(prefix = "chaos.security", name = "enabled", havingValue = "true", matchIfMissing = true)
    @EnableConfigurationProperties(ChaosResourceServerProperties.class)
    static class ReactiveResourceServerSecurityConfiguration {

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnProperty(
                prefix = "chaos.security.token",
                name = "type",
                havingValue = "jwt",
                matchIfMissing = true)
        static class ReactiveJwtRevocationFallbackConfiguration {

            @Bean
            @ConditionalOnMissingBean(JwtRevocationService.class)
            @ConditionalOnProperty(
                    prefix = "chaos.security.token.jwt",
                    name = "revocation-check-enabled",
                    havingValue = "true",
                    matchIfMissing = true)
            @UnsafeForProduction(value = NoopJwtRevocationService.class,
                    message = "chaos-web-reactive: 生产环境不能使用 NoopJwtRevocationService，请引入 chaos-redis-starter 与 chaos-security-redis 或关闭 JWT 撤销检查")
            JwtRevocationService reactiveJwtRevocationService() {
                return new NoopJwtRevocationService();
            }
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(NimbusReactiveJwtDecoder.class)
        static class ReactiveJwtDecoderConfiguration {

            @Bean
            @ConditionalOnMissingBean(ReactiveJwtDecoder.class)
            @ConditionalOnProperty(prefix = "spring.security.oauth2.resourceserver.jwt", name = "jwk-set-uri")
            ReactiveJwtDecoder reactiveJwtDecoder(
                    ChaosResourceServerProperties tokenProperties,
                    Environment environment) {
                return ReactiveResourceServerSupport.createJwtDecoder(
                        ReactiveResourceServerSettingsFactory.create(
                                environment, tokenProperties).getJwt());
            }
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(SpringReactiveOpaqueTokenIntrospector.class)
        static class ReactiveOpaqueIntrospectorConfiguration {

            @Bean
            @ConditionalOnMissingBean(ReactiveOpaqueTokenIntrospector.class)
            @ConditionalOnProperty(
                    prefix = "spring.security.oauth2.resourceserver.opaquetoken",
                    name = {"introspection-uri", "client-id", "client-secret"})
            ReactiveOpaqueTokenIntrospector reactiveOpaqueTokenIntrospector(
                    ChaosResourceServerProperties tokenProperties,
                    Environment environment,
                    ObjectProvider<ChaosMetrics> metricsProvider) {
                return ReactiveResourceServerSupport.createOpaqueTokenIntrospector(
                        ReactiveResourceServerSettingsFactory.create(
                                environment, tokenProperties).getOpaqueToken(),
                        metricsProvider.getIfAvailable());
            }
        }

        /**
         * 启动期快速校验响应式资源服务器鉴权配置完整性，避免缺失解码器或内省凭据时静默退化为全站运行时 401。
         */
        @Bean
        @ConditionalOnMissingBean(name = "chaosReactiveResourceServerSecurityVerifier")
        SmartInitializingSingleton chaosReactiveResourceServerSecurityVerifier(
                ChaosResourceServerProperties tokenProperties,
                Environment environment,
                ObjectProvider<ReactiveJwtDecoder> jwtDecoderProvider,
                ObjectProvider<ReactiveOpaqueTokenIntrospector> opaqueTokenIntrospectorProvider) {
            return () -> verifySecurityConfiguration(
                    ReactiveResourceServerSettingsFactory.create(environment, tokenProperties),
                    environment,
                    jwtDecoderProvider.getIfAvailable(),
                    opaqueTokenIntrospectorProvider.getIfAvailable());
        }

        @Bean
        @ConditionalOnMissingBean(ReactiveBearerAuthenticationWebFilter.class)
        ReactiveBearerAuthenticationWebFilter reactiveBearerAuthenticationWebFilter(
                ChaosResourceServerProperties tokenProperties,
                Environment environment,
                ObjectProvider<ReactiveJwtDecoder> jwtDecoderProvider,
                ObjectProvider<JwtRevocationService> jwtRevocationServiceProvider,
                ObjectProvider<ReactiveOpaqueTokenIntrospector> opaqueTokenIntrospectorProvider,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            return new ReactiveBearerAuthenticationWebFilter(
                    ReactiveResourceServerSettingsFactory.create(environment, tokenProperties),
                    jwtDecoderProvider.getIfAvailable(),
                    jwtRevocationServiceProvider.getIfAvailable(),
                    opaqueTokenIntrospectorProvider.getIfAvailable(),
                    metricsProvider.getIfAvailable());
        }

        private static void verifySecurityConfiguration(
                ReactiveResourceServerSettings security,
                Environment environment,
                ReactiveJwtDecoder jwtDecoder,
                ReactiveOpaqueTokenIntrospector opaqueIntrospector) {
            if (security.getTokenType() == ReactiveResourceServerSettings.TokenType.OPAQUE) {
                ReactiveResourceServerSettings.OpaqueToken opaque = security.getOpaqueToken();
                if ((isBlank(opaque.getIntrospectionUri())
                        || isBlank(opaque.getClientId())
                        || isBlank(opaque.getClientSecret()))
                        && opaqueIntrospector == null) {
                    throw new ChaosDiagnosticException(new ChaosDiagnostic(
                            "响应式资源服务开启了 Opaque Token 鉴权，但缺少内省端点或客户端凭据",
                            List.of(
                                    "chaos.security.enabled=true（默认）且 chaos.security.token.type=opaque",
                                    "spring.security.oauth2.resourceserver.opaquetoken.introspection-uri、client-id 或 client-secret 未完整配置，"
                                            + "且容器内无自定义 ReactiveOpaqueTokenIntrospector Bean"),
                            List.of(
                                    "完整配置 spring.security.oauth2.resourceserver.opaquetoken.introspection-uri、client-id 与 client-secret",
                                    "或注册自定义 ReactiveOpaqueTokenIntrospector Bean，或改用 chaos.security.token.type=jwt",
                                    "服务不需要鉴权时设置 chaos.security.enabled=false")));
                }
                return;
            }

            ReactiveResourceServerSettings.Jwt jwt = security.getJwt();
            if (isBlank(jwt.getJwkSetUri()) && jwtDecoder == null) {
                throw new ChaosDiagnosticException(new ChaosDiagnostic(
                        "响应式资源服务开启了 JWT 鉴权，但没有可用的 JWT 解码器",
                        List.of(
                                "chaos.security.enabled=true（默认）且 chaos.security.token.type=jwt（默认）",
                                "未配置 spring.security.oauth2.resourceserver.jwt.jwk-set-uri，容器内也无自定义 ReactiveJwtDecoder Bean"),
                        List.of(
                                "配置 spring.security.oauth2.resourceserver.jwt.jwk-set-uri（授权服务器 /oauth2/jwks 地址），"
                                        + "并在生产环境同时配置 issuer-uri 与 audiences",
                                "或注册自定义 ReactiveJwtDecoder Bean，或改用 chaos.security.token.type=opaque",
                                "服务不需要鉴权时设置 chaos.security.enabled=false")));
            }
            if (ProductionSafety.isProductionEnvironment(environment)
                    && (isBlank(jwt.getIssuerUri()) || hasNoValidAudience(jwt.getAudiences()))) {
                ProductionSafety.report(environment, List.of(
                        "chaos-web-reactive: 生产环境必须配置 spring.security.oauth2.resourceserver.jwt.issuer-uri 与 "
                                + "audiences，否则同一 JWKS 为其他客户端或受众签发的 token 也能通过认证"));
            }
        }

        private static boolean isBlank(String value) {
            return value == null || value.isBlank();
        }

        private static boolean hasNoValidAudience(List<String> audiences) {
            return audiences == null || audiences.stream().allMatch(ReactiveResourceServerSecurityConfiguration::isBlank);
        }
    }

    /**
     * 服务端推送（SSE），{@code chaos.web.push.enabled=true} 时生效。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(ObjectMapper.class)
    @ConditionalOnProperty(prefix = "chaos.web.push", name = "enabled", havingValue = "true")
    static class ReactivePushConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @UnsafeForProduction(value = LocalPushRelay.class,
                message = "chaos-web-reactive: 生产环境不能使用 LocalPushRelay，多实例时连接在其他实例上的用户收不到推送，请引入 chaos-redis-starter")
        PushRelay reactiveLocalPushRelay() {
            return new LocalPushRelay();
        }

        @Bean
        @ConditionalOnMissingBean
        @UnsafeForProduction(value = InMemoryPushTicketStore.class,
                message = "chaos-web-reactive: 生产环境不能使用 InMemoryPushTicketStore，多实例时连接票据无法跨实例兑换，请引入 chaos-redis-starter")
        PushTicketStore reactiveInMemoryPushTicketStore() {
            return new InMemoryPushTicketStore();
        }

        @Bean(destroyMethod = "close")
        @ConditionalOnMissingBean
        ReactiveSseConnectionRegistry reactiveSseConnectionRegistry(
                PushRelay pushRelay, ChaosWebReactiveProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            ChaosWebReactiveProperties.Push push = properties.getPush();
            return new ReactiveSseConnectionRegistry(pushRelay, push.getConnectionTimeout(),
                    push.getHeartbeatInterval(), push.getMaxConnectionsPerUser(), push.getMaxTotalConnections(),
                    metricsProvider.getIfAvailable());
        }

        /**
         * 在 Web 容器优雅停机等待之前结束全部长连接，避免停机被拖到超时。
         */
        @Bean
        @ConditionalOnMissingBean(name = "chaosReactiveSseGracefulShutdownLifecycle")
        SmartLifecycle chaosReactiveSseGracefulShutdownLifecycle(ReactiveSseConnectionRegistry registry) {
            return new SmartLifecycle() {

                private volatile boolean running;

                @Override
                public void start() {
                    this.running = true;
                }

                @Override
                public void stop() {
                    this.running = false;
                    registry.close();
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
        ReactivePushService reactivePushService(PushRelay pushRelay, ObjectProvider<ObjectMapper> objectMapper) {
            return new ReactivePushService(pushRelay, objectMapper.getIfAvailable(ObjectMapper::new));
        }

        @Bean
        @ConditionalOnMissingBean
        ReactivePushController reactivePushController(
                ReactiveSseConnectionRegistry registry,
                PushTicketStore ticketStore,
                ChaosWebReactiveProperties properties,
                ObjectProvider<ReactivePushReplayHandler> replayHandler) {
            return new ReactivePushController(
                    registry, ticketStore, properties.getPush().getTicketTtl(), replayHandler.getIfAvailable());
        }

        @Bean
        @ConditionalOnMissingBean
        ReactivePushTicketWebFilter reactivePushTicketWebFilter(PushTicketStore ticketStore) {
            return new ReactivePushTicketWebFilter(ticketStore);
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(name = "io.micrometer.core.instrument.binder.MeterBinder")
        static class ReactivePushMetricsConfiguration {

            @Bean
            @ConditionalOnMissingBean(name = "chaosPushConnectionsMeterBinder")
            MeterBinder chaosPushConnectionsMeterBinder(ReactiveSseConnectionRegistry registry) {
                return meters -> Gauge.builder(ChaosMeterNames.PUSH_CONNECTIONS, registry,
                                ReactiveSseConnectionRegistry::connectionCount)
                        .description("SSE connections held by this instance")
                        .register(meters);
            }
        }
    }

    /**
     * 开放 API 签名校验装配，{@code chaos.security.api-signature.enabled=true} 时生效。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "com.chaos.security.api.signature.ApiSignatureVerifier",
            "org.springframework.security.oauth2.jwt.ReactiveJwtDecoder"
    })
    @ConditionalOnProperty(prefix = "chaos.security.api-signature", name = "enabled", havingValue = "true")
    @EnableConfigurationProperties(ReactiveApiSignatureProperties.class)
    static class ReactiveApiSignatureConfiguration {

        @Bean
        @ConditionalOnMissingBean
        ApiCredentialProvider reactiveApiCredentialProvider(ReactiveApiSignatureProperties properties) {
            return new StaticApiCredentialProvider(properties.toCredentials());
        }

        @Bean
        @ConditionalOnMissingBean
        @UnsafeForProduction(value = InMemoryNonceStore.class,
                message = "chaos-web-reactive: 生产环境不能使用 InMemoryNonceStore，多实例时无法阻止跨实例重放，请引入 chaos-redis-starter")
        NonceStore reactiveInMemoryNonceStore() {
            return new InMemoryNonceStore();
        }

        @Bean
        @ConditionalOnMissingBean
        ApiSignatureVerifier reactiveApiSignatureVerifier(
                ApiCredentialProvider credentialProvider,
                NonceStore nonceStore,
                ReactiveApiSignatureProperties properties,
                ObjectProvider<Clock> clock) {
            return new ApiSignatureVerifier(
                    credentialProvider, nonceStore, properties.getWindow(), clock.getIfAvailable(Clock::systemUTC));
        }

        @Bean
        @ConditionalOnMissingBean
        ReactiveApiSignatureWebFilter reactiveApiSignatureWebFilter(
                ApiSignatureVerifier verifier,
                ReactiveApiSignatureProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider,
                ObjectProvider<MessageSource> messageSourceProvider) {
            return new ReactiveApiSignatureWebFilter(
                    verifier,
                    properties.getPaths(),
                    properties.getMaxBodyBytes(),
                    metricsProvider.getIfAvailable(),
                    messageSourceProvider.getIfAvailable());
        }
    }

    /**
     * 响应式出站 {@code WebClient} 上下文透传、熔断舱壁与 {@code @LoadBalanced} 构建器治理。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({WebClient.class, WebClientCustomizer.class})
    @EnableConfigurationProperties({ChaosCloudProperties.class, ChaosResilienceProperties.class})
    static class ReactiveWebClientConfiguration {

        @Bean(name = "chaosReactiveWebClientResilienceRegistry")
        @ConditionalOnProperty(
                prefix = "chaos.resilience",
                name = "enabled",
                havingValue = "true",
                matchIfMissing = true)
        @ConditionalOnMissingBean(name = "chaosReactiveWebClientResilienceRegistry")
        ResilienceRegistry chaosReactiveWebClientResilienceRegistry(
                ChaosResilienceProperties resilienceProperties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            return new ResilienceRegistry(
                    "http-client",
                    resilienceProperties.toPolicy(),
                    resilienceProperties.toPolicyOverrides(),
                    metricsProvider.getIfAvailable());
        }

        @Bean
        @ConditionalOnMissingBean
        ReactiveTraceExchangeFilterFunction reactiveTraceExchangeFilterFunction() {
            return new ReactiveTraceExchangeFilterFunction(true);
        }

        @Bean
        @ConditionalOnBean(name = "chaosReactiveWebClientResilienceRegistry")
        @ConditionalOnMissingBean
        ReactiveResilienceExchangeFilterFunction reactiveResilienceExchangeFilterFunction(
                @Qualifier("chaosReactiveWebClientResilienceRegistry") ResilienceRegistry registry) {
            return new ReactiveResilienceExchangeFilterFunction(registry);
        }

        /**
         * 透传当前请求令牌。令牌由 {@code ReactiveBearerAuthenticationWebFilter} 认证后写入 Reactor Context，
         * 未启用响应式认证时没有令牌可透传。
         */
        @Bean
        @ConditionalOnMissingBean(ReactiveServiceTokenProvider.class)
        @ConditionalOnMode(property = "chaos.cloud.service-token.mode", value = "relay")
        ReactiveServiceTokenProvider reactiveRelayTokenProvider(Environment environment) {
            if (!environment.getProperty("chaos.security.enabled", Boolean.class, Boolean.TRUE)) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "chaos.cloud.service-token.mode=relay，但没有可透传的令牌",
                        "chaos.security.enabled=false，入站令牌不会经过认证并写入上下文",
                        "开启 chaos.security.enabled，或改用 client-credentials 模式，或注册自定义 ReactiveServiceTokenProvider"));
            }
            return RelayedBearerToken.provider();
        }

        /**
         * 以本服务身份申请令牌。
         */
        @Bean
        @ConditionalOnMissingBean(ReactiveServiceTokenProvider.class)
        @ConditionalOnMode(property = "chaos.cloud.service-token.mode", value = "client-credentials")
        ReactiveServiceTokenProvider reactiveClientCredentialsTokenProvider(
                ChaosCloudProperties properties, ObjectProvider<Clock> clock) {
            ChaosCloudProperties.ServiceToken token = properties.getServiceToken();
            ServiceTokenSettings.requireClientCredentials("chaos.cloud.service-token",
                    token.getAuthServerUrl(), token.getClientId(), token.getClientSecret());
            return new ReactiveClientCredentialsTokenProvider(
                    WebClient.create(),
                    ServiceTokenSettings.tokenEndpoint(token.getAuthServerUrl()),
                    token.getClientId(),
                    token.getClientSecret(),
                    token.getScope(),
                    clock.getIfAvailable(Clock::systemUTC));
        }

        /**
         * 为全局非 {@code @LoadBalanced} {@link WebClient.Builder} 挂载链路与弹性过滤器（默认仅透传 W3C 链路头，
         * 不向外网第三方域名透传内部 {@code X-Tenant-Id}/{@code X-User-Id}/{@code X-Gray-Tag}）。
         */
        @Bean(name = "chaosReactiveWebClientCustomizer")
        @ConditionalOnMissingBean(name = "chaosReactiveWebClientCustomizer")
        WebClientCustomizer chaosReactiveWebClientCustomizer(
                ObjectProvider<ReactiveResilienceExchangeFilterFunction> resilienceFilterProvider) {
            ReactiveTraceExchangeFilterFunction externalSafeTraceFilter = new ReactiveTraceExchangeFilterFunction(false);
            ReactiveResilienceExchangeFilterFunction resilienceFilter = resilienceFilterProvider.getIfAvailable();
            return builder -> builder.filters(filters -> {
                if (filters.stream().noneMatch(ReactiveTraceExchangeFilterFunction.class::isInstance)) {
                    filters.add(0, externalSafeTraceFilter);
                }
                if (resilienceFilter != null
                        && filters.stream().noneMatch(ReactiveResilienceExchangeFilterFunction.class::isInstance)) {
                    filters.add(resilienceFilter);
                }
            });
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass({WebClient.class, LoadBalanced.class})
        @ConditionalOnProperty(
                prefix = "chaos.cloud.web-client",
                name = "load-balanced",
                havingValue = "true",
                matchIfMissing = true)
        static class LoadBalancedWebClientConfiguration {

            @Bean(name = "loadBalancedWebClientBuilder")
            @LoadBalanced
            @ConditionalOnMissingBean(name = "loadBalancedWebClientBuilder")
            WebClient.Builder loadBalancedWebClientBuilder(
                    ReactiveTraceExchangeFilterFunction internalTraceFilter,
                    ObjectProvider<WebClientCustomizer> customizers) {
                WebClient.Builder builder = WebClient.builder();
                builder.filter(internalTraceFilter);
                customizers.orderedStream().forEach(customizer -> customizer.customize(builder));
                return builder;
            }

            @Bean(name = "chaosLoadBalancedWebClientPostProcessor")
            @ConditionalOnMissingBean(name = "chaosLoadBalancedWebClientPostProcessor")
            static BeanPostProcessor chaosLoadBalancedWebClientPostProcessor(
                    ConfigurableListableBeanFactory beanFactory,
                    ObjectProvider<ReactiveTraceExchangeFilterFunction> internalTraceFilterProvider,
                    ObjectProvider<ReactiveServiceTokenProvider> serviceTokenProvider,
                    @Qualifier("chaosReactiveWebClientCustomizer")
                    ObjectProvider<WebClientCustomizer> chaosCustomizerProvider) {
                return new BeanPostProcessor() {
                    @Override
                    public Object postProcessAfterInitialization(Object bean, String beanName) {
                        if (bean instanceof WebClient.Builder builder && isLoadBalancedBean(beanFactory, beanName)) {
                            ReactiveTraceExchangeFilterFunction internalTrace = internalTraceFilterProvider.getIfAvailable();
                            if (internalTrace != null) {
                                builder.filters(filters -> {
                                    filters.removeIf(ReactiveTraceExchangeFilterFunction.class::isInstance);
                                    filters.add(0, internalTrace);
                                });
                            }
                            ReactiveServiceTokenProvider tokens = serviceTokenProvider.getIfAvailable();
                            if (tokens != null) {
                                builder.filters(filters -> {
                                    if (filters.stream().noneMatch(
                                            ReactiveServiceTokenExchangeFilterFunction.class::isInstance)) {
                                        filters.add(Math.min(1, filters.size()),
                                                new ReactiveServiceTokenExchangeFilterFunction(tokens));
                                    }
                                });
                            }
                            WebClientCustomizer customizer = chaosCustomizerProvider.getIfAvailable();
                            if (customizer != null) {
                                customizer.customize(builder);
                            }
                        }
                        return bean;
                    }
                };
            }

            private static boolean isLoadBalancedBean(ConfigurableListableBeanFactory beanFactory, String beanName) {
                if (!beanFactory.containsBeanDefinition(beanName)) {
                    return false;
                }
                Annotation annotation = beanFactory.findAnnotationOnBean(beanName, LoadBalanced.class);
                return annotation != null;
            }
        }
    }

    /**
     * 注册生产安全检查器，阻止仅限开发实现的内存响应式限流/幂等/撤销存储流入生产。
     */
    @Bean
    @ConditionalOnMissingBean(ProductionSafetyEnforcer.class)
    public ProductionSafetyEnforcer chaosWebReactiveProductionSafetyChecker(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory) {
        return new ProductionSafetyEnforcer(environment, beanFactory);
    }
}
