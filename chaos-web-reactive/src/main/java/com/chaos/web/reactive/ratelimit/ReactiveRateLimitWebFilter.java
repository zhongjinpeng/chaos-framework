package com.chaos.web.reactive.ratelimit;

import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import com.chaos.web.reactive.filter.ReactiveErrorResponseWriter;
import com.chaos.core.net.ForwardedClientIpResolver;
import com.chaos.web.reactive.filter.ReactiveForwardedRequests;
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
 * 按"客户端 IP + 请求路径"计数。客户端 IP 通过 {@code chaos.web.reactive.forwarding.trusted-proxies}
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
        String key = resolveKey(exchange, path);
        return rateLimiter.tryAcquire(key, config.getDefaultPermitsPerSecond())
                .onErrorResume(ex -> {
                    log.warn("Reactive rate limiter error for key={}: {}", key, ex.getMessage());
                    if (config.isFailOpen()) {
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
                            ChaosMeterNames.TAG_DIMENSION, "ip-path");
                    return ReactiveErrorResponseWriter.write(
                            exchange, HttpStatus.TOO_MANY_REQUESTS, CommonErrorCode.TOO_MANY_REQUESTS, messageSource);
                });
    }

    private static boolean shouldSkip(
            ServerWebExchange exchange,
            ChaosWebReactiveProperties.RateLimit config,
            String path) {
        if (config.getSkipPaths().isEmpty()) {
            return false;
        }
        String rawUri = exchange.getRequest().getURI().getRawPath();
        if (rawUri == null || rawUri.indexOf(';') >= 0 || rawUri.indexOf('\\') >= 0) {
            return false;
        }
        String lowerRaw = rawUri.toLowerCase(Locale.ROOT);
        if (lowerRaw.contains("..") || lowerRaw.contains("%2e") || lowerRaw.contains("%2f")
                || lowerRaw.contains("%5c") || lowerRaw.contains("%25") || lowerRaw.contains("%3b")
                || lowerRaw.contains("%00") || path.isEmpty() || path.contains("//")) {
            return false;
        }
        for (String segment : path.split("/", -1)) {
            if (".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        for (String skip : config.getSkipPaths()) {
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

    private String resolveKey(ServerWebExchange exchange, String path) {
        String client = ReactiveForwardedRequests.clientIp(exchange, clientIpResolver);
        return (client.isBlank() ? "unknown" : client) + ":" + path;
    }
}
