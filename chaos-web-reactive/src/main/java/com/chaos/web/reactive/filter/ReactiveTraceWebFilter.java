package com.chaos.web.reactive.filter;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.ContextIdentifiers;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.net.ForwardedClientIpResolver;
import com.chaos.trace.TraceContext;
import com.chaos.trace.TracePropagationContext;
import com.chaos.trace.W3cTraceContext;
import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * WebFlux 响应式 Trace、灰度标签与 SLF4J MDC 桥接过滤器。
 *
 * <p>解析入站 W3C {@code traceparent} / {@code tracestate} / {@code baggage} 与 {@code X-Trace-Id}，
 * 回写响应头，将 {@link RequestContextSnapshot} 与 {@link TracePropagationContext} 写入 Reactor {@code Context}
 * 和 {@link ServerWebExchange} 属性，并在响应式信号回调（{@code doFirst} / {@code doOnEach} / {@code doFinally}）
 * 中将 {@code traceId}、{@code spanId}、{@code tenantId}、{@code userId}、{@code grayTag} 同步至 SLF4J {@link MDC}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveTraceWebFilter implements WebFilter, Ordered {

    /**
     * 过滤器顺序：在访问日志、限流、认证、租户与幂等过滤器之前执行。
     */
    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 2;

    private static final String MDC_SCHEDULER_HOOK_KEY = "com.chaos.web.reactive.mdc";

    private static final AtomicBoolean SCHEDULER_HOOK_INSTALLED = new AtomicBoolean(false);

    private static final Logger log = LoggerFactory.getLogger(ReactiveTraceWebFilter.class);

    private final String applicationName;

    private final ForwardedClientIpResolver clientIpResolver;

    private final boolean trustIdentityHeaders;

    private final boolean trustGrayHeader;

    /**
     * 创建不信任任何身份请求头的过滤器。
     *
     * @param applicationName 当前应用名，写入上下文快照
     */
    public ReactiveTraceWebFilter(String applicationName) {
        this(applicationName, new ForwardedClientIpResolver(), false, false);
    }

    /**
     * 创建过滤器。
     *
     * @param applicationName 当前应用名，写入上下文快照
     * @param clientIpResolver 可信代理判定器，不能为空
     * @param trustIdentityHeaders 是否采信可信代理透传的身份请求头
     */
    public ReactiveTraceWebFilter(
            String applicationName,
            ForwardedClientIpResolver clientIpResolver,
            boolean trustIdentityHeaders) {
        this(applicationName, clientIpResolver, trustIdentityHeaders, false);
    }

    /**
     * 创建支持灰度请求头信任策略的过滤器。
     *
     * @param applicationName 当前应用名，写入上下文快照
     * @param clientIpResolver 可信代理判定器，不能为空
     * @param trustIdentityHeaders 是否采信可信代理透传的身份请求头
     * @param trustGrayHeader 是否无条件信任入站 {@code X-Gray-Tag} 请求头
     */
    public ReactiveTraceWebFilter(
            String applicationName,
            ForwardedClientIpResolver clientIpResolver,
            boolean trustIdentityHeaders,
            boolean trustGrayHeader) {
        this.applicationName = applicationName == null ? "" : applicationName;
        this.clientIpResolver = Objects.requireNonNull(clientIpResolver, "clientIpResolver must not be null");
        this.trustIdentityHeaders = trustIdentityHeaders;
        this.trustGrayHeader = trustGrayHeader;
        installMdcSchedulerHook();
        if (trustIdentityHeaders && !clientIpResolver.hasTrustedProxies()) {
            log.warn("chaos.web.reactive.forwarding.trust-identity-headers=true 但未配置 trusted-proxies，身份请求头仍会被忽略");
        }
    }

    /**
     * 建立请求上下文、保留 W3C 传播状态并在信号生命周期内桥接 MDC。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        HttpHeaders headers = exchange.getRequest().getHeaders();
        Optional<W3cTraceContext> upstreamW3c = W3cTraceContext.parse(headers.getFirst(ChaosHeaders.TRACEPARENT));
        String traceId = firstNonBlank(
                upstreamW3c.map(W3cTraceContext::traceId).orElse(""),
                ContextIdentifiers.sanitizeTraceId(headers.getFirst(ChaosHeaders.TRACE_ID)),
                TraceContext.newId());
        String spanId = TraceContext.newSpanId();
        String traceFlags = upstreamW3c.map(W3cTraceContext::traceFlags).orElse(W3cTraceContext.SAMPLED_FLAGS);
        W3cTraceContext currentW3c = W3cTraceContext.from(traceId, spanId, traceFlags).orElse(null);
        TracePropagationContext propagationContext = new TracePropagationContext(
                currentW3c,
                headers.getFirst(ChaosHeaders.TRACESTATE),
                headers.getFirst(ChaosHeaders.BAGGAGE));

        boolean trustedProxy = clientIpResolver.isTrustedProxy(ReactiveForwardedRequests.remoteAddress(exchange));
        boolean identityTrusted = trustIdentityHeaders && trustedProxy;
        String tenantId = identityTrusted
                ? ContextIdentifiers.sanitizeIdentifier("tenantId", headers.getFirst(ChaosHeaders.TENANT_ID))
                : "";
        String userId = identityTrusted
                ? ContextIdentifiers.sanitizeIdentifier("userId", headers.getFirst(ChaosHeaders.USER_ID))
                : "";
        String grayTag = (trustGrayHeader || trustedProxy)
                ? ContextIdentifiers.sanitizeIdentifier("grayTag", headers.getFirst(ChaosHeaders.GRAY_TAG))
                : "";
        String clientIp = ReactiveForwardedRequests.clientIp(exchange, clientIpResolver);

        RequestContextSnapshot snapshot = new RequestContextSnapshot(
                traceId, spanId, tenantId, userId, applicationName, grayTag);
        ReactiveRequestContext.putInExchange(exchange, snapshot);
        exchange.getAttributes().put(ReactiveRequestContext.PROPAGATION_ATTRIBUTE, propagationContext);

        HttpHeaders responseHeaders = exchange.getResponse().getHeaders();
        responseHeaders.set(ChaosHeaders.TRACE_ID, traceId);
        responseHeaders.set(ChaosHeaders.SPAN_ID, spanId);
        propagationContext.traceparent().ifPresent(value -> responseHeaders.set(ChaosHeaders.TRACEPARENT, value));
        propagationContext.traceStateValue().ifPresent(value -> responseHeaders.set(ChaosHeaders.TRACESTATE, value));

        Mono<Void> pipeline = Mono.defer(() -> {
                    syncMdc(exchange, snapshot, clientIp);
                    return chain.filter(exchange);
                })
                .doOnEach(signal -> {
                    if (!signal.isOnComplete() && !signal.isOnError() && !signal.isOnNext()) {
                        return;
                    }
                    RequestContextSnapshot contextual = signal.getContextView()
                            .getOrDefault(RequestContextSnapshot.class, snapshot);
                    syncMdc(exchange, contextual, clientIp);
                })
                .doFinally(signalType -> MdcSupport.clearFrameworkKeys())
                .contextWrite(ctx -> ctx
                        .put(RequestContextSnapshot.class, snapshot)
                        .put(TracePropagationContext.class, propagationContext));

        return new Mono<>() {
            @Override
            public void subscribe(CoreSubscriber<? super Void> actual) {
                Map<String, String> previous = MdcSupport.copy();
                syncMdc(exchange, snapshot, clientIp);
                try {
                    pipeline.subscribe(actual);
                } finally {
                    MdcSupport.restore(previous);
                }
            }
        };
    }

    /**
     * 返回过滤器顺序。
     */
    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    /**
     * 将当前请求快照同步到当前线程的 SLF4J {@link MDC}。
     *
     * @param exchange 当前请求交换对象
     * @param fallback 兜底快照
     * @param clientIp 客户端 IP
     */
    public static void syncMdc(ServerWebExchange exchange, RequestContextSnapshot fallback, String clientIp) {
        RequestContextSnapshot active = ReactiveRequestContext.fromExchange(exchange);
        RequestContextSnapshot target = active != null ? active : fallback;
        if (target != null) {
            syncMdcKey(MdcKeys.TRACE_ID, target.traceId());
            syncMdcKey(MdcKeys.SPAN_ID, target.spanId());
            syncMdcKey(MdcKeys.TENANT_ID, target.tenantId());
            syncMdcKey(MdcKeys.USER_ID, target.userId());
            syncMdcKey(MdcKeys.GRAY_TAG, target.grayTag());
            syncMdcKey(MdcKeys.APP_NAME, target.appName());
        }
        if (exchange != null) {
            MdcSupport.putIfNotBlank(MdcKeys.URI, exchange.getRequest().getPath().value());
        }
        MdcSupport.putIfNotBlank(MdcKeys.IP, clientIp);
    }

    private static void installMdcSchedulerHook() {
        if (SCHEDULER_HOOK_INSTALLED.compareAndSet(false, true)) {
            Schedulers.onScheduleHook(MDC_SCHEDULER_HOOK_KEY, task -> {
                Map<String, String> captured = MDC.getCopyOfContextMap();
                if (captured == null || captured.isEmpty()) {
                    return task;
                }
                return () -> {
                    Map<String, String> previous = MDC.getCopyOfContextMap();
                    try {
                        MDC.setContextMap(captured);
                        task.run();
                    } finally {
                        MdcSupport.restore(previous);
                    }
                };
            });
        }
    }

    private static void syncMdcKey(String key, String value) {
        if (value == null || value.isBlank()) {
            MDC.remove(key);
        } else {
            MdcSupport.putIfNotBlank(key, value);
        }
    }

    private static String firstNonBlank(String... values) {
        for (String val : values) {
            if (val != null && !val.isBlank()) {
                return val.trim();
            }
        }
        return "";
    }
}
