package com.chaos.web.idempotent;

import com.chaos.core.idempotent.IdempotentRecord;
import com.chaos.core.idempotent.IdempotentRecordStore;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.web.config.ChaosWebProperties;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 幂等响应快照采集过滤器。
 *
 * <p>{@code HandlerInterceptor} 拿不到响应体：{@code afterCompletion} 执行时消息转换器已经把 JSON 写进了
 * 响应输出流，没有任何 API 能再读回来。因此采集必须放在过滤器里，使用带内存上限与流式媒体熔断保护的
 * {@link BoundedBodyCaptureResponseWrapper} 旁路采集响应体，等拦截器在 {@code afterCompletion} 里确认本次请求成功后，
 * 再由本过滤器写入 {@link IdempotentRecordStore}。</p>
 *
 * <p>同时开启 {@link #shouldNotFilterAsyncDispatch()} 返回 {@code false}，使 {@code CompletableFuture} /
 * {@code DeferredResult} 等异步控制器在 {@code ASYNC} 派发阶段写出结果后同样能正确完成响应快照采集。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class IdempotentResponseReplayFilter extends OncePerRequestFilter {

    /**
     * 同名多值响应头在 {@link IdempotentRecord#headers()} 中的无损拼接分隔符（HTTP 头单值禁止包含换行符）。
     */
    static final String MULTI_HEADER_DELIMITER = "\n";

    /**
     * 可能改变服务端状态、因而需要幂等保护的请求方法。
     */
    private static final Set<String> MUTATING_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private static final Logger log = LoggerFactory.getLogger(IdempotentResponseReplayFilter.class);

    private final IdempotentRecordStore recordStore;

    private final ChaosWebProperties properties;

    private final ChaosMetrics metrics;

    /**
     * 创建响应快照采集过滤器，不上报指标。
     *
     * @param recordStore 响应快照存储
     * @param properties Web 配置属性
     */
    public IdempotentResponseReplayFilter(IdempotentRecordStore recordStore, ChaosWebProperties properties) {
        this(recordStore, properties, null);
    }

    /**
     * 创建响应快照采集过滤器。
     *
     * @param recordStore 响应快照存储
     * @param properties Web 配置属性
     * @param metrics 治理指标上报端口，可为 {@code null}
     */
    public IdempotentResponseReplayFilter(
            IdempotentRecordStore recordStore, ChaosWebProperties properties, ChaosMetrics metrics) {
        this.recordStore = recordStore;
        this.properties = properties;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * 允许在 Servlet {@code ASYNC} 派发阶段继续执行，捕获 {@code CompletableFuture} / {@code DeferredResult} 的最终响应。
     */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    /**
     * 只在开启响应回放（或开启载荷摘要）且请求方法可能触发幂等时才执行包装。
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        boolean replayEnabled = properties.getIdempotent().getReplay().isEnabled();
        boolean payloadDigestEnabled = properties.getIdempotent().isIncludePayloadDigest();
        if ((!replayEnabled && !payloadDigestEnabled)
                || request.getMethod() == null
                || !MUTATING_METHODS.contains(request.getMethod())) {
            return true;
        }
        String accept = request.getHeader("Accept");
        return accept != null && accept.contains("text/event-stream");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpServletRequest effectiveRequest = request;
        if (!DispatcherType.ASYNC.equals(request.getDispatcherType())
                && properties.getIdempotent().isIncludePayloadDigest()
                && !(request instanceof BoundedPrefixRequestWrapper)
                && IdempotentPayloadCachingFilter.isCacheableRequest(request)) {
            effectiveRequest = new BoundedPrefixRequestWrapper(
                    request, properties.getIdempotent().maxPayloadDigestBytes());
        }
        if (!properties.getIdempotent().getReplay().isEnabled()) {
            chain.doFilter(effectiveRequest, response);
            return;
        }
        long maxBodySize = properties.getIdempotent().getReplay().getMaxBodySize().toBytes();
        BoundedBodyCaptureResponseWrapper wrapper = response instanceof BoundedBodyCaptureResponseWrapper existing
                ? existing
                : new BoundedBodyCaptureResponseWrapper(response, maxBodySize,
                        () -> request.getAttribute(IdempotentInterceptor.REPLAY_CAPTURE_ENABLED_ATTR) != null);
        chain.doFilter(effectiveRequest, wrapper);
        wrapper.flushCapture();
        if (effectiveRequest.isAsyncStarted()) {
            // 首次派发启动了异步处理，响应体将在后续 ASYNC 派发完成后写出并采集。
            return;
        }
        saveRecordIfRequested(effectiveRequest, wrapper, maxBodySize);
    }

    /**
     * 拦截器确认请求成功后才会写入采集标记，这里只负责读取有界缓冲并保存。
     */
    private void saveRecordIfRequested(
            HttpServletRequest request, BoundedBodyCaptureResponseWrapper wrapper, long maxBodySize) {
        Object key = request.getAttribute(IdempotentInterceptor.REPLAY_CAPTURE_ATTR);
        if (!(key instanceof String idempotentKey)) {
            return;
        }
        request.removeAttribute(IdempotentInterceptor.REPLAY_CAPTURE_ATTR);
        if (wrapper.isStreaming()) {
            log.debug("Skip idempotent response record for streaming content-type={}, key={}",
                    wrapper.getContentType(), idempotentKey);
            metrics.increment(ChaosMeterNames.IDEMPOTENT_RECORD_SKIPPED, ChaosMeterNames.TAG_REASON, "streaming");
            return;
        }
        if (wrapper.isOverflowed()) {
            log.info("Response body exceeds chaos.web.idempotent.replay.max-body-size ({} > {} bytes), "
                            + "duplicate requests will be rejected with 409 instead of replayed, key={}",
                    wrapper.getTotalWrittenBytes(), maxBodySize, idempotentKey);
            metrics.increment(ChaosMeterNames.IDEMPOTENT_RECORD_SKIPPED, ChaosMeterNames.TAG_REASON, "too-large");
            return;
        }
        IdempotentRecord record = new IdempotentRecord(
                wrapper.getStatus(),
                wrapper.getContentType(),
                wrapper.getCapturedBody(),
                storedHeaders(wrapper),
                Instant.now().toEpochMilli());
        try {
            recordStore.save(idempotentKey, record, properties.getIdempotent().getTtl());
        } catch (RuntimeException ex) {
            // 快照写入失败只影响后续能否回放，不应把已经成功的业务响应变成 500。
            log.warn("Failed to save idempotent response record, key={}", idempotentKey, ex);
            metrics.increment(ChaosMeterNames.IDEMPOTENT_RECORD_SKIPPED, ChaosMeterNames.TAG_REASON, "error");
        }
    }

    /**
     * 只保留配置指定的响应头，并无损保留同名多值响应头。
     */
    private Map<String, String> storedHeaders(HttpServletResponse wrapper) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (String name : properties.getIdempotent().getReplay().getStoredHeaders()) {
            if (name == null || name.isBlank()) {
                continue;
            }
            Collection<String> rawValues = wrapper.getHeaders(name);
            if (rawValues == null || rawValues.isEmpty()) {
                continue;
            }
            List<String> values = new ArrayList<>(rawValues.size());
            for (String value : rawValues) {
                if (value != null) {
                    values.add(value);
                }
            }
            if (!values.isEmpty()) {
                headers.put(name, values.size() == 1
                        ? values.get(0)
                        : String.join(MULTI_HEADER_DELIMITER, values));
            }
        }
        return headers;
    }
}
