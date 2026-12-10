package com.chaos.gateway.filter;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.core.ratelimit.RateLimitContext;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.gateway.ratelimit.GatewayRateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 鉴权前按客户端 IP 的粗粒度限流（默认关闭）。
 *
 * <p>{@link GatewayRateLimitFilter} 排在鉴权之后，以便按用户、租户计数；代价是鉴权失败（401）的请求不经过限流。
 * 攻击者用随机 Bearer 值刷受保护路径时，每个请求都要验签或调用一次授权服务器 introspection。
 * 本过滤器排在黑名单之后、鉴权之前，只按 IP 计数，配置
 * {@code chaos.gateway.rate-limit.pre-auth-permits-per-second} 为正数时生效；IP 按可信代理列表解析，
 * {@code OPTIONS} 预检请求不计数。</p>
 *
 * <p>网关位于负载均衡或 Ingress 之后时必须配置 {@code chaos.web.forwarding.trusted-proxies}，否则所有请求的客户端 IP
 * 都是代理地址，共用一个桶，整个网关会被限制在该速率。</p>
 *
 * @author Michael
 * @since 2.0.1
 */
public class GatewayPreAuthRateLimitFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(GatewayPreAuthRateLimitFilter.class);

    private final ChaosGatewayProperties properties;

    private final GatewayRateLimiter rateLimiter;

    private final ChaosMetrics metrics;

    /**
     * 创建鉴权前限流过滤器。
     *
     * @param properties 网关配置
     * @param rateLimiter 限流端口
     * @param metrics 治理指标端口，可为 {@code null}
     */
    public GatewayPreAuthRateLimitFilter(
            ChaosGatewayProperties properties,
            GatewayRateLimiter rateLimiter,
            ChaosMetrics metrics) {
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        int permits = properties.getRateLimit().getPreAuthPermitsPerSecond();
        // CORS 预检（OPTIONS）由浏览器自动发出、不携带凭据，不计入鉴权前限流，避免挤占真实请求的配额。
        if (permits <= 0
                || HttpMethod.OPTIONS.equals(exchange.getRequest().getMethod())
                || GatewayWhitelistMatcher.matchesAny(exchange, properties.getRateLimit().getSkipPaths())) {
            return chain.filter(exchange);
        }
        String clientIp = ClientIpResolver.resolve(exchange, properties.shared().getTrustedProxies());
        String key = "gateway:pre-auth:ip=" + (clientIp == null || clientIp.isBlank() ? "unknown" : clientIp);
        return Mono.defer(() -> rateLimiter.tryAcquire(new RateLimitContext(key, permits)))
                .onErrorResume(ex -> {
                    boolean failOpen = properties.getRateLimit().isFailOpen();
                    log.warn("Pre-auth rate limiter unavailable, failOpen={}, exceptionType={}",
                            failOpen, ex.getClass().getName());
                    metrics.increment(ChaosMeterNames.RATE_LIMIT_ERRORS,
                            ChaosMeterNames.TAG_SOURCE, "gateway",
                            ChaosMeterNames.TAG_OUTCOME, failOpen ? "fail-open" : "fail-closed");
                    return Mono.just(failOpen);
                })
                .flatMap(allowed -> {
                    if (allowed) {
                        return chain.filter(exchange);
                    }
                    metrics.increment(ChaosMeterNames.RATE_LIMIT_REJECTED,
                            ChaosMeterNames.TAG_SOURCE, "gateway",
                            ChaosMeterNames.TAG_DIMENSION, "pre-auth");
                    return GatewayErrorResponseWriter.tooManyRequests(exchange);
                });
    }

    /**
     * 在黑名单（+10）之后、鉴权（+30）之前执行。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }
}
