package com.chaos.web.filter;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.ContextIdentifiers;
import com.chaos.core.context.RequestContextAttributes;
import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import com.chaos.trace.RequestTiming;
import com.chaos.trace.RequestTimingContext;
import com.chaos.trace.TraceContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 访问日志过滤器。
 *
 * <p>记录请求方法、URI、响应状态和耗时，并将耗时写入 MDC 供 JSON 日志输出。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class AccessLogFilter extends OncePerRequestFilter {

    private static final Logger accessLog = LoggerFactory.getLogger("ACCESS_LOG");

    private static final long SLOW_REQUEST_NANOS = 1_000_000_000L;

    private static final List<String> EXCLUDED_PATHS =
            List.of("/actuator/**", "/metrics", "/metrics/**");

    private final String appName;

    private final String environment;

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    /**
     * 创建请求访问和耗时日志过滤器。
     */
    public AccessLogFilter(String appName, String environment) {
        this.appName = appName;
        this.environment = environment;
    }

    /**
     * 计算请求耗时并输出访问日志。
     *
     * <p>异步请求（{@code Callable}、{@code DeferredResult}、SSE 等）在首次分派返回时尚未完成，此时的状态码和耗时都不准确；
     * 这种情况下改为注册 {@link AsyncListener}，在异步处理真正完成时按最终状态码与完整耗时输出一条日志。</p>
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        RequestTiming timing = RequestTiming.start();
        boolean failed = false;
        try (RequestTimingContext.Scope ignored = RequestTimingContext.open(timing)) {
            filterChain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException | Error exception) {
            failed = true;
            throw exception;
        } finally {
            String traceId = TraceContext.traceId();
            if (!failed && request.isAsyncStarted()) {
                request.getAsyncContext().addListener(new CompletionLogger(timing, traceId), request, response);
            } else {
                log(request, response, timing, traceId, failed, false);
            }
        }
    }

    private void log(
            HttpServletRequest request,
            HttpServletResponse response,
            RequestTiming timing,
            String traceId,
            boolean failed,
            boolean streaming) {
        RequestTiming.Snapshot snapshot = timing.snapshot();
        long costMs = Math.round(snapshot.totalMillis());
        Map<String, String> previousMdc = MdcSupport.copy();
        try {
            MDC.put(MdcKeys.COST, Long.toString(costMs));
            if (traceId != null && !traceId.isBlank()) {
                MDC.put(MdcKeys.TRACE_ID, traceId);
            }
            putIdentityMdc(request);
            logTiming(request, response, snapshot, traceId, failed, streaming);
        } finally {
            MdcSupport.restore(previousMdc);
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return EXCLUDED_PATHS.stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }

    private void logTiming(
            HttpServletRequest request,
            HttpServletResponse response,
            RequestTiming.Snapshot snapshot,
            String traceId,
            boolean executionFailed,
            boolean streaming) {
        boolean failed = executionFailed || response.getStatus() >= 400;
        // SSE 等流式响应的耗时就是连接存活时长，按慢请求告警没有意义
        boolean slow = !streaming && snapshot.totalNanos() >= SLOW_REQUEST_NANOS;
        String message = "event=request_timing env={} service={} protocol=http method={} path={} status={} "
                + "trace_id={} request_id={} total_ms={} stages={} counts={} slow={} slowest_stage={}";
        Object[] arguments = {
                environment,
                appName,
                request.getMethod(),
                request.getRequestURI(),
                response.getStatus(),
                traceId,
                sanitizeRequestId(request.getHeader(ChaosHeaders.REQUEST_ID)),
                snapshot.totalMillis(),
                snapshot.stageMillis(),
                snapshot.stageCounts(),
                slow,
                snapshot.slowestStage()
        };
        if (failed || slow) {
            accessLog.warn(message, arguments);
        } else {
            accessLog.info(message, arguments);
        }
    }

    /**
     * 请求 ID 来自客户端，必须校验格式后再写日志，防止换行符伪造日志行。
     */
    private static String sanitizeRequestId(String requestId) {
        return ContextIdentifiers.sanitizeTraceId(requestId);
    }

    private static void putIdentityMdc(HttpServletRequest request) {
        putIfNotBlank(MdcKeys.USER_ID, request.getAttribute(RequestContextAttributes.USER_ID));
        putIfNotBlank(MdcKeys.TENANT_ID, request.getAttribute(RequestContextAttributes.TENANT_ID));
        putIfNotBlank(MdcKeys.GRAY_TAG, request.getAttribute(RequestContextAttributes.GRAY_TAG));
    }

    private static void putIfNotBlank(String key, Object value) {
        if (value != null && !value.toString().isBlank()) {
            MDC.put(key, value.toString());
        }
    }

    private static boolean isStreaming(HttpServletResponse response) {
        String contentType = response.getContentType();
        return contentType != null && contentType.toLowerCase(java.util.Locale.ROOT).startsWith("text/event-stream");
    }

    /**
     * 异步请求完成时输出访问日志；超时与错误只做标记，统一在必定到达的 {@code onComplete} 中输出一次。
     */
    private final class CompletionLogger implements AsyncListener {

        private final RequestTiming timing;

        private final String traceId;

        private volatile boolean errored;

        private volatile boolean timedOut;

        private CompletionLogger(RequestTiming timing, String traceId) {
            this.timing = timing;
            this.traceId = traceId;
        }

        @Override
        public void onComplete(AsyncEvent event) {
            HttpServletResponse response = (HttpServletResponse) event.getSuppliedResponse();
            boolean streaming = isStreaming(response);
            // SSE 连接到期超时是客户端重连的正常流程，不算失败
            boolean failed = errored || (timedOut && !streaming);
            log((HttpServletRequest) event.getSuppliedRequest(), response, timing, traceId, failed, streaming);
        }

        @Override
        public void onTimeout(AsyncEvent event) {
            timedOut = true;
        }

        @Override
        public void onError(AsyncEvent event) {
            errored = true;
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            // 异步再次开始（如重新 startAsync）时 Servlet 容器要求重新注册监听器
            event.getAsyncContext().addListener(this, event.getSuppliedRequest(), event.getSuppliedResponse());
        }
    }
}
