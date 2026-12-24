package com.chaos.web.reactive.ratelimit;

import com.chaos.core.ratelimit.RateLimitContext;
import com.chaos.core.ratelimit.RateLimitFailurePolicy;
import com.chaos.core.ratelimit.RateLimitWindows;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.annotation.AnnotatedElementUtils;
import com.chaos.core.net.RequestPaths;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import com.chaos.web.reactive.filter.ReactiveErrorResponseWriter;
import com.chaos.core.net.ForwardedClientIpResolver;
import com.chaos.web.reactive.filter.ReactiveForwardedRequests;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * WebFlux 响应式全局限流过滤器。
 *
 * <p>执行顺序位于响应式认证（+12）与租户准入（+15）之后、幂等（+20）之前。
 * 按"主体 + 路由"计数：已认证请求的主体是租户与用户，匿名请求是客户端 IP；路由由
 * {@link ReactiveRateLimitRouteResolver} 解析为与路径变量无关的标识（默认依次为处理方法签名、函数式路由模式、
 * 归一化的路径模板），解析器返回空时同一主体共用一个兜底桶，不再按原始路径分桶——否则换一个路径变量就能绕过限流。
 * 未提供解析器时（直接 new 的旧用法）保持按原始路径计数。客户端 IP 通过 {@code chaos.web.forwarding.trusted-proxies}
 * 解析：部署在网关或负载均衡之后时，必须配置可信代理，否则所有请求都会落到代理 IP 的同一个桶里。
 * 客户端自带的 {@code X-Forwarded-For} 只有在直连地址属于可信代理时才会被采信，无法用来伪造或稀释限流。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveRateLimitWebFilter implements WebFilter, Ordered {

    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 18;
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();
    private static final Logger log = LoggerFactory.getLogger(ReactiveRateLimitWebFilter.class);

    private final ChaosWebReactiveProperties properties;
    private final ReactiveRateLimiter rateLimiter;
    private final ChaosMetrics metrics;
    private final ForwardedClientIpResolver clientIpResolver;
    private final MessageSource messageSource;
    private final ReactiveRateLimitRouteResolver routeResolver;

    private final Map<String, Duration> windows = new ConcurrentHashMap<>();

    /**
     * 无法解析路由时使用的兜底桶标识。
     */
    static final String FALLBACK_ROUTE = "*";

    /**
     * 创建响应式限流过滤器。
     */
    public ReactiveRateLimitWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveRateLimiter rateLimiter,
            ChaosMetrics metrics) {
        this(properties, rateLimiter, metrics, null);
    }

    /**
     * 创建支持应用 {@link MessageSource} 国际化的响应式限流过滤器。
     */
    public ReactiveRateLimitWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveRateLimiter rateLimiter,
            ChaosMetrics metrics,
            MessageSource messageSource) {
        this(properties, rateLimiter, metrics, messageSource, null);
    }

    /**
     * 创建按路由标识计数的响应式限流过滤器。
     *
     * @param routeResolver 路由标识解析器；为 {@code null} 时按原始请求路径计数
     */
    public ReactiveRateLimitWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveRateLimiter rateLimiter,
            ChaosMetrics metrics,
            MessageSource messageSource,
            ReactiveRateLimitRouteResolver routeResolver) {
        this.routeResolver = routeResolver;
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter must not be null");
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.clientIpResolver = new ForwardedClientIpResolver(properties.getForwarding().getTrustedProxies());
        this.messageSource = messageSource;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ChaosWebReactiveProperties.RateLimit config = properties.getRateLimit();
        if (!config.isEnabled()) {
            return chain.filter(exchange);
        }
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (shouldSkip(exchange, config, path)) {
            return chain.filter(exchange);
        }
        return resolveRule(exchange, config)
                .flatMap(rule -> resolveKey(exchange, path).flatMap(key -> limit(exchange, chain, config, key, rule)));
    }

    /**
     * 读取控制器方法（其次是类）上的 {@link RateLimit}，没有标注时使用全局默认值。
     */
    private Mono<Rule> resolveRule(ServerWebExchange exchange, ChaosWebReactiveProperties.RateLimit config) {
        Rule defaults = new Rule(
                config.getDefaultPermitsPerSecond(), RateLimitContext.DEFAULT_WINDOW, RateLimitFailurePolicy.DEFAULT);
        if (routeResolver == null) {
            return Mono.just(defaults);
        }
        return routeResolver.resolveHandlerMethod(exchange)
                .onErrorResume(ex -> Mono.empty())
                .map(handlerMethod -> {
                    RateLimit annotation = handlerMethod.getMethodAnnotation(RateLimit.class);
                    if (annotation == null) {
                        annotation = AnnotatedElementUtils.findMergedAnnotation(
                                handlerMethod.getBeanType(), RateLimit.class);
                    }
                    if (annotation == null) {
                        return defaults;
                    }
                    String window = annotation.window();
                    return new Rule(
                            RateLimitWindows.effectivePermits(annotation.permits(), annotation.permitsPerSecond(),
                                    config.getDefaultPermitsPerSecond()),
                            window.isBlank()
                                    ? RateLimitContext.DEFAULT_WINDOW
                                    : windows.computeIfAbsent(window, RateLimitWindows::parse),
                            annotation.onError());
                })
                .defaultIfEmpty(defaults);
    }

    /**
     * 单次请求生效的限流规则。
     *
     * @param permits 窗口内许可数
     * @param window 统计窗口
     * @param onError 限流存储不可用时的处理策略
     */
    private record Rule(int permits, Duration window, RateLimitFailurePolicy onError) {
    }

    private Mono<Void> limit(
            ServerWebExchange exchange,
            WebFilterChain chain,
            ChaosWebReactiveProperties.RateLimit config,
            String key,
            Rule rule) {
        Mono<Boolean> acquire = RateLimitContext.DEFAULT_WINDOW.equals(rule.window())
                ? rateLimiter.tryAcquire(key, rule.permits())
                : rateLimiter.tryAcquire(key, rule.permits(), rule.window());
        return acquire
                .onErrorResume(ex -> {
                    log.warn("Reactive rate limiter error for key={}, exceptionType={}", key, ex.getClass().getName());
                    // 全局默认拒绝：放行意味着打挂 Redis 就能关掉防刷；只读接口可用 @RateLimit(onError = ALLOW) 单独放行。
                    if (rule.onError().failOpen(config.isFailOpen())) {
                        metrics.increment(ChaosMeterNames.RATE_LIMIT_ERRORS,
                                ChaosMeterNames.TAG_SOURCE, "web-reactive",
                                ChaosMeterNames.TAG_OUTCOME, "fail-open");
                        return Mono.just(true);
                    }
                    metrics.increment(ChaosMeterNames.RATE_LIMIT_ERRORS,
                            ChaosMeterNames.TAG_SOURCE, "web-reactive",
                            ChaosMeterNames.TAG_OUTCOME, "fail-closed");
                    return Mono.just(false);
                })
                .flatMap(allowed -> {
                    if (Boolean.TRUE.equals(allowed)) {
                        return chain.filter(exchange);
                    }
                    metrics.increment(ChaosMeterNames.RATE_LIMIT_REJECTED,
                            ChaosMeterNames.TAG_SOURCE, "web-reactive",
                            ChaosMeterNames.TAG_DIMENSION, key.startsWith("user:") ? "user" : "ip");
                    return ReactiveErrorResponseWriter.write(
                            exchange, HttpStatus.TOO_MANY_REQUESTS, CommonErrorCode.TOO_MANY_REQUESTS, messageSource);
                });
    }

    private static boolean shouldSkip(
            ServerWebExchange exchange,
            ChaosWebReactiveProperties.RateLimit config,
            String path) {
        if (config.getExcludePaths().isEmpty()) {
            return false;
        }
        if (RequestPaths.isAmbiguous(exchange.getRequest().getURI().getRawPath(), path)) {
            return false;
        }
        for (String skip : config.getExcludePaths()) {
            if (skip != null && !skip.isBlank() && PATH_MATCHER.match(skip, path)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    private Mono<String> resolveKey(ServerWebExchange exchange, String path) {
        String principal = principal(exchange);
        if (routeResolver == null) {
            return Mono.just(principal + ":" + path);
        }
        return routeResolver.resolve(exchange)
                .onErrorResume(ex -> Mono.empty())
                .filter(route -> !route.isBlank())
                .defaultIfEmpty(FALLBACK_ROUTE)
                .map(route -> principal + ":" + route);
    }

    private String principal(ServerWebExchange exchange) {
        RequestContextSnapshot context = ReactiveRequestContext.fromExchange(exchange);
        if (context != null && context.userId() != null && !context.userId().isBlank()) {
            String tenant = context.tenantId() == null ? "" : context.tenantId();
            return "user:" + tenant + ":" + context.userId();
        }
        String client = ReactiveForwardedRequests.clientIp(exchange, clientIpResolver);
        return "ip:" + (client.isBlank() ? "unknown" : client);
    }
}
