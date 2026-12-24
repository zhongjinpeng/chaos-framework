package com.chaos.web.reactive.filter;

import static com.chaos.core.text.TextValues.firstNonBlankTrimmed;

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

/**
 * WebFlux 响应式 Trace、灰度标签与 SLF4J MDC 桥接过滤器。
 *
 * <p>解析入站 W3C {@code traceparent} / {@code tracestate} / {@code baggage} 与 {@code X-Trace-Id}，
 * 回写响应头，将 {@link RequestContextSnapshot} 与 {@link TracePropagationContext} 写入 Reactor {@code Context}
 * 和 {@link ServerWebExchange} 属性，并在响应式信号回调（{@code doFirst} / {@code doOnEach} / {@code doFinally}）
 * 中将 {@code traceId}、{@code spanId}、{@code tenantId}、{@code userId}、{@code grayTag} 同步至 SLF4J {@link MDC}。</p>
 *
 * <p>跨线程 MDC：过滤器同时把 {@link ReactiveMdcContext} 写入 Reactor {@code Context}；开启 Reactor 自动上下文传播
 * （{@code Hooks.enableAutomaticContextPropagation()}）并注册 {@link ReactiveMdcThreadLocalAccessor} 后，
 * 任何线程切换（含 {@code Mono.fromFuture} 在非 Reactor 线程完成）都会恢复本请求的 MDC。自动配置默认完成这两步
 * （见 {@link ReactiveMdcContextPropagation}）；应用显式设置 {@code spring.reactor.context-propagation=limited}
 * 时只在本过滤器的信号回调中同步 MDC。过滤器不再安装作用于整个 JVM 的 {@code Schedulers.onScheduleHook}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveTraceWebFilter implements WebFilter, Ordered {

    /**
     * 过滤器顺序：在访问日志、限流、认证、租户与幂等过滤器之前执行。
     */
    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 2;

    private static final Logger log = LoggerFactory.getLogger(ReactiveTraceWebFilter.class);

    private final String applicationName;

    private final ForwardedClientIpResolver clientIpResolver;

    private final boolean trustIdentityHeaders;

    private final boolean trustGrayHeader;

    private volatile boolean trustBaggageHeaders;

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
        if (trustIdentityHeaders && !clientIpResolver.hasTrustedProxies()) {
            log.warn("chaos.web.forwarding.trust-identity-headers=true 但未配置 trusted-proxies，身份请求头仍会被忽略");
        }
    }

    /**
     * 设置是否无条件接受入站 {@code tracestate} / {@code baggage}，默认只接受可信代理传入的值。
     *
     * @param trustBaggageHeaders 是否无条件接受
     * @since 4.4.0
     */
    public void setTrustBaggageHeaders(boolean trustBaggageHeaders) {
        this.trustBaggageHeaders = trustBaggageHeaders;
    }

    /**
     * 建立请求上下文、保留 W3C 传播状态并在信号生命周期内桥接 MDC。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        HttpHeaders headers = exchange.getRequest().getHeaders();
        Optional<W3cTraceContext> upstreamW3c = W3cTraceContext.parse(headers.getFirst(ChaosHeaders.TRACEPARENT));
        String traceId = firstNonBlankTrimmed(
                upstreamW3c.map(W3cTraceContext::traceId).orElse(""),
                ContextIdentifiers.sanitizeTraceId(headers.getFirst(ChaosHeaders.TRACE_ID)),
                TraceContext.newId());
        String spanId = TraceContext.newSpanId();
        String traceFlags = upstreamW3c.map(W3cTraceContext::traceFlags).orElse(W3cTraceContext.SAMPLED_FLAGS);
        W3cTraceContext currentW3c = W3cTraceContext.from(traceId, spanId, traceFlags).orElse(null);
        boolean trustedProxy = clientIpResolver.isTrustedProxy(ReactiveForwardedRequests.remoteAddress(exchange));
        // tracestate / baggage 会原样转发给所有下游，只接受可信对端传入的值。
        TracePropagationContext propagationContext = TracePropagationContext.inbound(
                currentW3c,
                headers.getFirst(ChaosHeaders.TRACESTATE),
                headers.getFirst(ChaosHeaders.BAGGAGE),
                trustBaggageHeaders || trustedProxy);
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
                        .put(TracePropagationContext.class, propagationContext)
                        .put(ReactiveMdcContext.KEY, new ReactiveMdcContext(exchange, snapshot, clientIp)));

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

    private static void syncMdcKey(String key, String value) {
        if (value == null || value.isBlank()) {
            MDC.remove(key);
        } else {
            MdcSupport.putIfNotBlank(key, value);
        }
    }
}
