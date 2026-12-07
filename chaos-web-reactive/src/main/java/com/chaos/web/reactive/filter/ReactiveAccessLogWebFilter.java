package com.chaos.web.reactive.filter;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.ContextIdentifiers;
import com.chaos.core.context.RequestContextAttributes;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.trace.RequestTiming;
import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

/**
 * WebFlux 响应式访问与耗时日志过滤器。
 *
 * <p>输出与 Servlet {@code AccessLogFilter} 完全对齐的 {@code event=request_timing} 结构化访问日志，
 * 并在日志记录瞬间补齐 {@code traceId}、{@code userId}、{@code tenantId}、{@code grayTag} 与 {@code cost} MDC 字段。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveAccessLogWebFilter implements WebFilter, Ordered {

    /**
     * 位于 {@link ReactiveTraceWebFilter}（{@code +2}）之后执行，确保拿到已生成的 traceId。
     */
    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 4;

    private static final Logger accessLog = LoggerFactory.getLogger("ACCESS_LOG");

    private static final long SLOW_REQUEST_NANOS = 1_000_000_000L;

    private static final List<String> EXCLUDED_PATHS = List.of("/actuator/**", "/metrics", "/metrics/**");

    private final String appName;

    private final String environment;

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /**
     * 创建响应式访问与耗时日志过滤器。
     *
     * @param appName 当前应用名
     * @param environment 当前激活环境名
     */
    public ReactiveAccessLogWebFilter(String appName, String environment) {
        this.appName = appName == null ? "application" : appName;
        this.environment = environment == null ? "default" : environment;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (shouldSkip(exchange)) {
            return chain.filter(exchange);
        }
        RequestTiming timing = RequestTiming.start();
        exchange.getAttributes().put(RequestTiming.ATTRIBUTE_NAME, timing);
        return chain.filter(exchange)
                .doFinally(signalType -> logTiming(exchange, timing.snapshot(), signalType));
    }

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    private boolean shouldSkip(ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        return EXCLUDED_PATHS.stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }

    private void logTiming(ServerWebExchange exchange, RequestTiming.Snapshot timingSnapshot, SignalType signalType) {
        HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        int status = statusCode != null
                ? statusCode.value()
                : (signalType == SignalType.ON_ERROR ? 500 : 200);
        boolean failed = signalType == SignalType.ON_ERROR || status >= 400;
        boolean slow = timingSnapshot.totalNanos() >= SLOW_REQUEST_NANOS;
        long costMs = Math.round(timingSnapshot.totalMillis());

        RequestContextSnapshot ctxSnapshot = ReactiveRequestContext.fromExchange(exchange);
        String traceId = ctxSnapshot != null ? ctxSnapshot.traceId() : "";
        HttpMethod method = exchange.getRequest().getMethod();
        String methodName = method == null ? "UNKNOWN" : method.name();
        String path = exchange.getRequest().getPath().value();
        String requestId = ContextIdentifiers.sanitizeTraceId(
                exchange.getRequest().getHeaders().getFirst(ChaosHeaders.REQUEST_ID));

        String message = "event=request_timing env={} service={} protocol=http method={} path={} status={} "
                + "trace_id={} request_id={} total_ms={} stages={} counts={} slow={} slowest_stage={}";
        Object[] arguments = {
                environment,
                appName,
                methodName,
                path,
                status,
                traceId,
                requestId,
                timingSnapshot.totalMillis(),
                timingSnapshot.stageMillis(),
                timingSnapshot.stageCounts(),
                slow,
                timingSnapshot.slowestStage()
        };

        Map<String, String> previousMdc = MdcSupport.copy();
        try {
            MDC.put(MdcKeys.COST, Long.toString(costMs));
            MdcSupport.putIfNotBlank(MdcKeys.TRACE_ID, traceId);
            if (ctxSnapshot != null) {
                MdcSupport.putIfNotBlank(MdcKeys.SPAN_ID, ctxSnapshot.spanId());
                MdcSupport.putIfNotBlank(MdcKeys.APP_NAME, ctxSnapshot.appName());
                MdcSupport.putIfNotBlank(MdcKeys.USER_ID, ctxSnapshot.userId());
                MdcSupport.putIfNotBlank(MdcKeys.TENANT_ID, ctxSnapshot.tenantId());
                MdcSupport.putIfNotBlank(MdcKeys.GRAY_TAG, ctxSnapshot.grayTag());
            }
            putAttributeIfNotBlank(MdcKeys.USER_ID, exchange.getAttribute(RequestContextAttributes.USER_ID));
            putAttributeIfNotBlank(MdcKeys.TENANT_ID, exchange.getAttribute(RequestContextAttributes.TENANT_ID));
            putAttributeIfNotBlank(MdcKeys.GRAY_TAG, exchange.getAttribute(RequestContextAttributes.GRAY_TAG));
            MdcSupport.putIfNotBlank(MdcKeys.URI, path);
            if (failed || slow) {
                accessLog.warn(message, arguments);
            } else {
                accessLog.info(message, arguments);
            }
        } finally {
            MdcSupport.restore(previousMdc);
        }
    }

    private static void putAttributeIfNotBlank(String key, Object value) {
        if (value != null && !value.toString().isBlank()) {
            MDC.put(key, value.toString());
        }
    }
}
