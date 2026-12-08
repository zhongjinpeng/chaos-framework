package com.chaos.gateway.filter;

import com.chaos.core.resilience.ResiliencePolicy;
import com.chaos.core.resilience.ResilienceRegistry;
import com.chaos.core.resilience.SemaphoreBulkhead;
import com.chaos.core.resilience.SlidingWindowCircuitBreaker;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Gateway 路由级断路器、并发舱壁与超时预算过滤器。
 *
 * <p>执行顺序位于路由解析（{@code RouteToRequestUrlFilter}）之后、Netty 转发之前，
 * 按路由 ID 独立统计 {@code 5xx}、连接异常与超时失败率；熔断打开或超时时返回统一 {@code 503}
 * {@code ApiResult} JSON，舱壁满载时返回统一 {@code 429} {@code ApiResult} JSON。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class GatewayResilienceFilter implements GlobalFilter, Ordered {

    /**
     * 位于路由解析（order=10000）之后、Netty 转发（LOWEST_PRECEDENCE）之前。
     */
    public static final int FILTER_ORDER = 10_100;

    private static final List<String> DEFAULT_STREAM_PATH_PATTERNS = List.of("/api/push/connect", "/ws/**", "/sse/**");
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final ResilienceRegistry registry;
    private final List<String> streamPathPatterns;

    /**
     * 创建 Gateway 弹性过滤器。
     */
    public GatewayResilienceFilter(ResilienceRegistry registry) {
        this(registry, DEFAULT_STREAM_PATH_PATTERNS);
    }

    /**
     * 创建支持自定义长连接豁免路径的 Gateway 弹性过滤器。
     */
    public GatewayResilienceFilter(ResilienceRegistry registry, List<String> streamPathPatterns) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
        this.streamPathPatterns = streamPathPatterns == null
                ? DEFAULT_STREAM_PATH_PATTERNS
                : List.copyOf(streamPathPatterns);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String resource = resolveRouteKey(exchange);
        ResilienceRegistry.ResourceGuard guard = registry.guard(resource);
        boolean longLivedStream = isLongLivedStream(exchange);
        SemaphoreBulkhead bulkhead = longLivedStream ? null : guard.bulkhead();
        if (bulkhead != null && !bulkhead.tryAcquire()) {
            registry.recordCall("bulkhead-full");
            return GatewayErrorResponseWriter.tooManyRequests(exchange);
        }

        SlidingWindowCircuitBreaker breaker = guard.circuitBreaker();
        long permitEpoch = breaker.tryAcquirePermitEpoch();
        if (permitEpoch < 0L) {
            if (bulkhead != null) {
                bulkhead.release();
            }
            registry.recordCall("circuit-open");
            return GatewayErrorResponseWriter.serviceUnavailable(exchange);
        }

        AtomicBoolean outcomeRecorded = new AtomicBoolean(false);
        ResiliencePolicy policy = guard.policy();
        Mono<Void> downstream = chain.filter(exchange);
        if (policy.hasTimeout() && !longLivedStream) {
            downstream = downstream.timeout(policy.callTimeout());
        }

        return downstream
                .then(Mono.<Void>fromRunnable(() -> {
                    if (outcomeRecorded.compareAndSet(false, true)) {
                        HttpStatusCode status = exchange.getResponse().getStatusCode();
                        if (status != null && status.is5xxServerError()) {
                            breaker.onFailure(permitEpoch);
                            registry.recordCall("failure");
                        } else {
                            breaker.onSuccess(permitEpoch);
                            registry.recordCall("success");
                        }
                    }
                }))
                .onErrorResume(ex -> {
                    if (outcomeRecorded.compareAndSet(false, true)) {
                        if (ex instanceof TimeoutException) {
                            breaker.onFailure(permitEpoch);
                            registry.recordCall("timeout");
                            return GatewayErrorResponseWriter.serviceUnavailable(exchange);
                        }
                        if (isServerError(ex)) {
                            breaker.onFailure(permitEpoch);
                            registry.recordCall("failure");
                        } else {
                            breaker.onSuccess(permitEpoch);
                        }
                    }
                    return Mono.<Void>error(ex);
                })
                .doFinally(signal -> {
                    if (outcomeRecorded.compareAndSet(false, true)) {
                        breaker.releasePermission(permitEpoch);
                        registry.recordCall("cancelled");
                    }
                    if (bulkhead != null) {
                        bulkhead.release();
                    }
                });
    }

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    private static String resolveRouteKey(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route != null && route.getId() != null && !route.getId().isBlank()) {
            return route.getId();
        }
        return "gateway-unmatched";
    }

    /**
     * 仅对 GET 方法且显式标注为流式路由（metadata {@code chaos.stream=true}）或命中流式路径白名单的 SSE/WebSocket 握手豁免舱壁与超时，
     * 防止外部客户端在普通 REST 接口伪造 {@code Accept: text/event-stream} 或 {@code Upgrade: websocket} 绕过网关弹性保护。
     */
    private boolean isLongLivedStream(ServerWebExchange exchange) {
        if (exchange.getRequest().getMethod() != HttpMethod.GET) {
            return false;
        }
        HttpHeaders headers = exchange.getRequest().getHeaders();
        boolean websocketHeader = "websocket".equalsIgnoreCase(headers.getUpgrade());
        String accept = headers.getFirst(HttpHeaders.ACCEPT);
        boolean sseHeader = accept != null && accept.toLowerCase(Locale.ROOT).contains(MediaType.TEXT_EVENT_STREAM_VALUE);
        if (!websocketHeader && !sseHeader) {
            return false;
        }
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route != null && Boolean.TRUE.equals(route.getMetadata().get("chaos.stream"))) {
            return true;
        }
        String path = exchange.getRequest().getURI().getPath();
        if (path == null) {
            return false;
        }
        for (String pattern : streamPathPatterns) {
            if (PATH_MATCHER.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isServerError(Throwable ex) {
        if (ex instanceof ResponseStatusException rse) {
            return rse.getStatusCode().is5xxServerError();
        }
        return true;
    }
}
