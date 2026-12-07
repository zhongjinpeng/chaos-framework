package com.chaos.autoconfigure.web.reactive;

import com.chaos.autoconfigure.support.ProductionSafetyEnforcer;
import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.net.ForwardedClientIpResolver;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.core.resilience.ResilienceRegistry;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.NoopJwtRevocationService;
import com.chaos.web.reactive.client.ReactiveResilienceExchangeFilterFunction;
import com.chaos.web.reactive.client.ReactiveTraceExchangeFilterFunction;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import com.chaos.web.reactive.exception.ReactiveGlobalExceptionHandler;
import com.chaos.web.reactive.filter.ReactiveAccessLogWebFilter;
import com.chaos.web.reactive.filter.ReactiveTraceWebFilter;
import com.chaos.web.reactive.idempotent.IdempotentRepositoryReactiveAdapter;
import com.chaos.web.reactive.idempotent.InMemoryReactiveIdempotentRepository;
import com.chaos.web.reactive.idempotent.ReactiveIdempotentRepository;
import com.chaos.web.reactive.idempotent.ReactiveIdempotentWebFilter;
import com.chaos.web.reactive.idempotent.RedisReactiveIdempotentRepository;
import com.chaos.web.reactive.ratelimit.InMemoryReactiveRateLimiter;
import com.chaos.web.reactive.ratelimit.RateLimiterReactiveAdapter;
import com.chaos.web.reactive.ratelimit.ReactiveRateLimitWebFilter;
import com.chaos.web.reactive.ratelimit.ReactiveRateLimiter;
import com.chaos.web.reactive.ratelimit.RedisReactiveRateLimiter;
import com.chaos.web.reactive.result.ReactiveResultHandler;
import com.chaos.web.reactive.security.ReactiveBearerAuthenticationWebFilter;
import com.chaos.web.reactive.security.ReactiveResourceServerSupport;
import com.chaos.web.reactive.xss.ReactiveSecurityWebFilter;
import java.lang.annotation.Annotation;
import java.util.Map;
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
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.reactive.function.client.WebClientCustomizer;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ReactiveAdapterRegistry;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.codec.ServerCodecConfigurer;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.introspection.NimbusReactiveOpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import org.springframework.web.reactive.DispatcherHandler;
import org.springframework.web.reactive.accept.RequestedContentTypeResolver;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * WebFlux 响应式业务栈自动装配。
 *
 * <p>仅在响应式 Web 应用且非 Spring Cloud Gateway 进程中启用（网关已有独立的安全、限流与降级过滤器链），
 * 为业务微服务提供统一 {@code ApiResult} 包装、全局异常处理、Trace/MDC/身份/灰度传播、访问日志、
 * 响应式 Bearer 资源服务器认证、分布式限流与幂等（同时兼容 Reactive Redis 与 {@code chaos-redis-starter} Redisson）、
 * 安全响应头及 {@code @LoadBalanced WebClient.Builder} 出站治理。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(
        afterName = {
                "org.springframework.boot.autoconfigure.data.redis.RedisReactiveAutoConfiguration",
                "com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration",
                "com.chaos.autoconfigure.security.redis.ChaosSecurityRedisAutoConfiguration",
                "org.springframework.boot.autoconfigure.web.reactive.WebFluxAutoConfiguration",
                "org.springframework.boot.autoconfigure.web.reactive.function.client.WebClientAutoConfiguration"
        },
        beforeName = {
                "org.springframework.cloud.client.loadbalancer.reactive.LoadBalancerBeanPostProcessorAutoConfiguration"
        })
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnClass(value = DispatcherHandler.class, name = "com.chaos.web.reactive.config.ChaosWebReactiveProperties")
@ConditionalOnMissingClass("org.springframework.cloud.gateway.filter.GlobalFilter")
@ConditionalOnProperty(prefix = "chaos.web.reactive", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ChaosWebReactiveProperties.class)
public class ChaosWebReactiveAutoConfiguration {

    /**
     * 注册 WebFlux 统一全局异常处理器。
     */
    @Bean
    @ConditionalOnMissingBean
    public ReactiveGlobalExceptionHandler reactiveGlobalExceptionHandler() {
        return new ReactiveGlobalExceptionHandler();
    }

    /**
     * 注册 WebFlux 统一 {@code ApiResult} 响应包装处理器。
     */
    @Bean
    @ConditionalOnMissingBean(ReactiveResultHandler.class)
    @ConditionalOnBean({ServerCodecConfigurer.class, RequestedContentTypeResolver.class})
    @ConditionalOnProperty(prefix = "chaos.web.reactive", name = "response-wrap-enabled", havingValue = "true", matchIfMissing = true)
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
    @ConditionalOnProperty(prefix = "chaos.web.reactive", name = "trace-enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveTraceWebFilter reactiveTraceWebFilter(
            @Value("${spring.application.name:application}") String applicationName,
            ChaosWebReactiveProperties properties) {
        ChaosWebReactiveProperties.Forwarding forwarding = properties.getForwarding();
        return new ReactiveTraceWebFilter(
                applicationName,
                new ForwardedClientIpResolver(forwarding.getTrustedProxies()),
                forwarding.isTrustIdentityHeaders(),
                forwarding.isTrustGrayHeader());
    }

    /**
     * 兼容 1.0.0 单参方法签名（默认不采信外部转发身份请求头）。
     *
     * @param applicationName 应用名称
     * @return 响应式追踪过滤器
     */
    public ReactiveTraceWebFilter reactiveTraceWebFilter(String applicationName) {
        return new ReactiveTraceWebFilter(applicationName);
    }

    /**
     * 注册响应式结构化访问与耗时日志过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web.reactive", name = "request-timing-enabled", havingValue = "true", matchIfMissing = true)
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
    @ConditionalOnProperty(prefix = "chaos.web.reactive", name = "xss-enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveSecurityWebFilter reactiveSecurityWebFilter() {
        return new ReactiveSecurityWebFilter();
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
    @ConditionalOnProperty(prefix = "chaos.web.reactive.rate-limit", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveRateLimitWebFilter reactiveRateLimitWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveRateLimiter rateLimiter,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new ReactiveRateLimitWebFilter(properties, rateLimiter, metricsProvider.getIfAvailable());
    }

    /**
     * 注册内存响应式幂等仓储（无任何分布式幂等存储时兜底，生产环境触发安全拦截）。
     */
    @Bean
    @ConditionalOnMissingBean(ReactiveIdempotentRepository.class)
    @UnsafeForProduction(value = InMemoryReactiveIdempotentRepository.class,
            message = "chaos-web-reactive: 生产环境不能使用 InMemoryReactiveIdempotentRepository，请引入 chaos-redis-starter 或 spring-boot-starter-data-redis-reactive")
    public ReactiveIdempotentRepository inMemoryReactiveIdempotentRepository(ChaosWebReactiveProperties properties) {
        return new InMemoryReactiveIdempotentRepository(properties.getIdempotent().getMaxLocalKeys());
    }

    /**
     * 注册响应式幂等校验过滤器。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.web.reactive.idempotent", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveIdempotentWebFilter reactiveIdempotentWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveIdempotentRepository repository,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new ReactiveIdempotentWebFilter(properties, repository, metricsProvider.getIfAvailable());
    }

    /**
     * 响应式资源服务器 Bearer 认证自动装配（{@code chaos.web.reactive.security.enabled=true} 时生效）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            LoginUser.class,
            JwtRevocationService.class,
            ReactiveJwtDecoder.class,
            ReactiveOpaqueTokenIntrospector.class
    })
    @ConditionalOnProperty(prefix = "chaos.web.reactive.security", name = "enabled", havingValue = "true")
    static class ReactiveResourceServerSecurityConfiguration {

        @Bean
        @ConditionalOnMissingBean(JwtRevocationService.class)
        @ConditionalOnProperty(
                prefix = "chaos.web.reactive.security.jwt",
                name = "revocation-check-enabled",
                havingValue = "true",
                matchIfMissing = true)
        @UnsafeForProduction(value = NoopJwtRevocationService.class,
                message = "chaos-web-reactive: 生产环境不能使用 NoopJwtRevocationService，请引入 chaos-redis-starter 与 chaos-security-redis 或关闭 JWT 撤销检查")
        JwtRevocationService reactiveJwtRevocationService() {
            return new NoopJwtRevocationService();
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(NimbusReactiveJwtDecoder.class)
        static class ReactiveJwtDecoderConfiguration {

            @Bean
            @ConditionalOnMissingBean(ReactiveJwtDecoder.class)
            @ConditionalOnProperty(prefix = "chaos.web.reactive.security.jwt", name = "jwk-set-uri")
            ReactiveJwtDecoder reactiveJwtDecoder(ChaosWebReactiveProperties properties) {
                return ReactiveResourceServerSupport.createJwtDecoder(properties.getSecurity().getJwt());
            }
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(NimbusReactiveOpaqueTokenIntrospector.class)
        static class ReactiveOpaqueIntrospectorConfiguration {

            @Bean
            @ConditionalOnMissingBean(ReactiveOpaqueTokenIntrospector.class)
            @ConditionalOnProperty(prefix = "chaos.web.reactive.security.opaque-token", name = "introspection-uri")
            ReactiveOpaqueTokenIntrospector reactiveOpaqueTokenIntrospector(
                    ChaosWebReactiveProperties properties,
                    ObjectProvider<ChaosMetrics> metricsProvider) {
                return ReactiveResourceServerSupport.createOpaqueTokenIntrospector(
                        properties.getSecurity().getOpaqueToken(),
                        metricsProvider.getIfAvailable());
            }
        }

        @Bean
        @ConditionalOnMissingBean(ReactiveBearerAuthenticationWebFilter.class)
        ReactiveBearerAuthenticationWebFilter reactiveBearerAuthenticationWebFilter(
                ChaosWebReactiveProperties properties,
                ObjectProvider<ReactiveJwtDecoder> jwtDecoderProvider,
                ObjectProvider<JwtRevocationService> jwtRevocationServiceProvider,
                ObjectProvider<ReactiveOpaqueTokenIntrospector> opaqueTokenIntrospectorProvider,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            return new ReactiveBearerAuthenticationWebFilter(
                    properties,
                    jwtDecoderProvider.getIfAvailable(),
                    jwtRevocationServiceProvider.getIfAvailable(),
                    opaqueTokenIntrospectorProvider.getIfAvailable(),
                    metricsProvider.getIfAvailable());
        }
    }

    /**
     * 响应式出站 {@code WebClient} 上下文透传、熔断舱壁与 {@code @LoadBalanced} 构建器治理。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({WebClient.class, WebClientCustomizer.class})
    @ConditionalOnProperty(prefix = "chaos.web.reactive.client", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class ReactiveWebClientConfiguration {

        @Bean(name = "chaosReactiveWebClientResilienceRegistry")
        @ConditionalOnProperty(
                prefix = "chaos.web.reactive.client.resilience",
                name = "enabled",
                havingValue = "true",
                matchIfMissing = true)
        @ConditionalOnMissingBean(name = "chaosReactiveWebClientResilienceRegistry")
        ResilienceRegistry chaosReactiveWebClientResilienceRegistry(
                ChaosWebReactiveProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            return new ResilienceRegistry(
                    "http-client",
                    properties.getClient().getResilience().toPolicy(),
                    Map.of(),
                    metricsProvider.getIfAvailable());
        }

        @Bean
        @ConditionalOnMissingBean
        ReactiveTraceExchangeFilterFunction reactiveTraceExchangeFilterFunction() {
            return new ReactiveTraceExchangeFilterFunction();
        }

        @Bean
        @ConditionalOnBean(name = "chaosReactiveWebClientResilienceRegistry")
        @ConditionalOnMissingBean
        ReactiveResilienceExchangeFilterFunction reactiveResilienceExchangeFilterFunction(
                @Qualifier("chaosReactiveWebClientResilienceRegistry") ResilienceRegistry registry) {
            return new ReactiveResilienceExchangeFilterFunction(registry);
        }

        @Bean(name = "chaosReactiveWebClientCustomizer")
        @ConditionalOnMissingBean(name = "chaosReactiveWebClientCustomizer")
        WebClientCustomizer chaosReactiveWebClientCustomizer(
                ReactiveTraceExchangeFilterFunction traceFilter,
                ObjectProvider<ReactiveResilienceExchangeFilterFunction> resilienceFilterProvider) {
            ReactiveResilienceExchangeFilterFunction resilienceFilter = resilienceFilterProvider.getIfAvailable();
            return builder -> builder.filters(filters -> {
                if (filters.stream().noneMatch(ReactiveTraceExchangeFilterFunction.class::isInstance)) {
                    filters.add(0, traceFilter);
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
                prefix = "chaos.web.reactive.client",
                name = "load-balanced-enabled",
                havingValue = "true",
                matchIfMissing = true)
        static class LoadBalancedWebClientConfiguration {

            @Bean(name = "loadBalancedWebClientBuilder")
            @LoadBalanced
            @ConditionalOnMissingBean(name = "loadBalancedWebClientBuilder")
            WebClient.Builder loadBalancedWebClientBuilder(ObjectProvider<WebClientCustomizer> customizers) {
                WebClient.Builder builder = WebClient.builder();
                customizers.orderedStream().forEach(customizer -> customizer.customize(builder));
                return builder;
            }

            @Bean(name = "chaosLoadBalancedWebClientPostProcessor")
            @ConditionalOnMissingBean(name = "chaosLoadBalancedWebClientPostProcessor")
            static BeanPostProcessor chaosLoadBalancedWebClientPostProcessor(
                    ConfigurableListableBeanFactory beanFactory,
                    @Qualifier("chaosReactiveWebClientCustomizer")
                    ObjectProvider<WebClientCustomizer> chaosCustomizerProvider) {
                return new BeanPostProcessor() {
                    @Override
                    public Object postProcessAfterInitialization(Object bean, String beanName) {
                        if (bean instanceof WebClient.Builder builder && isLoadBalancedBean(beanFactory, beanName)) {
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
    @ConditionalOnMissingBean(name = "chaosWebReactiveProductionSafetyChecker")
    public SmartInitializingSingleton chaosWebReactiveProductionSafetyChecker(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory) {
        return new ProductionSafetyEnforcer(environment, beanFactory);
    }
}
