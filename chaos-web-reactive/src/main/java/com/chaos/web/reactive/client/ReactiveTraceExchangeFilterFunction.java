package com.chaos.web.reactive.client;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.trace.TraceContext;
import com.chaos.trace.TracePropagationContext;
import com.chaos.trace.W3cTraceContext;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

/**
 * {@code WebClient} 出站链路追踪、身份与灰度标签透传过滤器。
 *
 * <p>优先从当前订阅链的 Reactor {@code Context} 中提取 {@link RequestContextSnapshot} 与
 * {@link TracePropagationContext}（若缺失则回退读取线程级 {@link RequestContext} / {@link TraceContext}），
 * 为每次下游 HTTP 请求生成新的子 {@code spanId} 并自动注入 {@code X-Trace-Id}、{@code X-Span-Id}、
 * {@code traceparent}、{@code tracestate}、{@code baggage}、{@code X-Tenant-Id}、{@code X-User-Id}
 * 与 {@code X-Gray-Tag} 请求头。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveTraceExchangeFilterFunction implements ExchangeFilterFunction {

    private final boolean propagateIdentityHeaders;

    /**
     * 创建默认全量透传（含租户、用户与灰度头）的出站过滤器，用于集群内部 {@code @LoadBalanced} 调用。
     */
    public ReactiveTraceExchangeFilterFunction() {
        this(true);
    }

    /**
     * 创建出站透传过滤器。
     *
     * @param propagateIdentityHeaders 是否向目标透传内部身份与灰度头（{@code X-Tenant-Id}、{@code X-User-Id}、
     * {@code X-Gray-Tag}、{@code baggage}）；访问外部第三方域名时应设为 {@code false} 防止内部身份泄露
     */
    public ReactiveTraceExchangeFilterFunction(boolean propagateIdentityHeaders) {
        this.propagateIdentityHeaders = propagateIdentityHeaders;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        return Mono.deferContextual(ctx -> {
            RequestContextSnapshot snapshot = ctx.getOrDefault(
                    RequestContextSnapshot.class,
                    RequestContext.current().orElse(null));
            TracePropagationContext propagation = ctx.getOrDefault(
                    TracePropagationContext.class,
                    TraceContext.propagationContext());

            String traceId = firstNonBlank(
                    snapshot == null ? "" : snapshot.traceId(),
                    TraceContext.traceId(),
                    TraceContext.newId());
            String childSpanId = TraceContext.newSpanId();
            String traceFlags = propagation != null && propagation.w3cTraceContext() != null
                    ? propagation.w3cTraceContext().traceFlags()
                    : W3cTraceContext.SAMPLED_FLAGS;
            W3cTraceContext outgoingW3c = W3cTraceContext.from(traceId, childSpanId, traceFlags).orElse(null);

            String tenantId = firstNonBlank(
                    snapshot == null ? "" : snapshot.tenantId(),
                    RequestContext.tenantId());
            String userId = firstNonBlank(
                    snapshot == null ? "" : snapshot.userId(),
                    RequestContext.userId());
            String grayTag = firstNonBlank(
                    snapshot == null ? "" : snapshot.grayTag(),
                    RequestContext.grayTag());

            ClientRequest mutated = ClientRequest.from(request)
                    .headers(headers -> {
                        headers.set(ChaosHeaders.TRACE_ID, traceId);
                        headers.set(ChaosHeaders.SPAN_ID, childSpanId);
                        if (outgoingW3c != null) {
                            headers.set(ChaosHeaders.TRACEPARENT, outgoingW3c.traceparent());
                        }
                        if (propagation != null) {
                            propagation.traceStateValue()
                                    .ifPresent(val -> headers.set(ChaosHeaders.TRACESTATE, val));
                            if (propagateIdentityHeaders) {
                                propagation.baggageValue()
                                        .ifPresent(val -> headers.set(ChaosHeaders.BAGGAGE, val));
                            }
                        }
                        if (propagateIdentityHeaders) {
                            if (!tenantId.isBlank()) {
                                headers.set(ChaosHeaders.TENANT_ID, tenantId);
                            }
                            if (!userId.isBlank()) {
                                headers.set(ChaosHeaders.USER_ID, userId);
                            }
                            if (!grayTag.isBlank()) {
                                headers.set(ChaosHeaders.GRAY_TAG, grayTag);
                            }
                        }
                    })
                    .build();
            return next.exchange(mutated);
        });
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return "";
    }
}
