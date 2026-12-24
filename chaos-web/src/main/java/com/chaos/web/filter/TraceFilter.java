package com.chaos.web.filter;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextAttributes;
import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import com.chaos.trace.TraceContext;
import com.chaos.trace.TraceContextSnapshot;
import com.chaos.trace.TraceHeaders;
import com.chaos.web.support.ClientIpResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet trace 上下文过滤器。
 *
 * <p>进入应用时解析 trace 请求头，写入 {@link TraceContext} 与 MDC，并在请求结束后清理所有线程上下文。</p>
 *
 * <p>身份请求头安全模型：{@code X-User-Id} / {@code X-Tenant-Id} 默认<b>不被信任</b>。
 * 原实现无条件读取这两个请求头写入上下文，攻击者可以直接伪造身份，并通过 MyBatis 租户插件跨租户读写数据、
 * 伪造审计主体，还会经 Feign/MQ 继续传给下游。现在只有同时满足以下条件才会采纳：</p>
 * <ol>
 *     <li>显式开启 {@code chaos.web.forwarding.trust-identity-headers=true}；</li>
 *     <li>请求直连对端命中 {@code chaos.web.forwarding.trusted-proxies}（例如网关所在网段）。</li>
 * </ol>
 * <p>未满足时身份只能来自认证结果（例如 chaos-security 的 SecurityContextRequestFilter）。
 * 灰度路由标签 {@code X-Gray-Tag} 在请求来自可信代理或显式开启 {@code trustGrayHeader} 时采纳。</p>
 *
 * <p>异步接口（{@code CompletableFuture}、{@code DeferredResult}、{@code Callable} 等）的返回值在 {@code ASYNC}
 * 再派发阶段才被包装和序列化，此时首次派发已经清理了线程上下文。过滤器在首次派发时把上下文快照存入请求属性，
 * {@code ASYNC} 派发时原样恢复（不重新生成 traceId），并补上认证阶段写入请求属性的用户与租户，
 * 保证 {@code Result.traceId}、字典翻译的租户与异常日志在异步接口上与同步接口一致。注册时需要包含 {@code ASYNC} 派发类型。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TraceFilter.class);

    /**
     * 请求属性：首次派发建立的上下文快照，供 {@code ASYNC} 再派发恢复。
     */
    static final String SNAPSHOT_ATTRIBUTE = TraceFilter.class.getName() + ".SNAPSHOT";

    private final String appName;

    private final ClientIpResolver clientIpResolver;

    private final boolean trustIdentityHeaders;

    private final boolean trustGrayHeader;

    private final CurrentSpanProvider currentSpanProvider;

    private volatile boolean trustBaggageHeaders;

    /**
     * 创建使用安全默认值的 trace 过滤器：不信任身份请求头，客户端 IP 取直连地址。
     *
     * @param appName 当前应用名称，用于日志字段
     */
    public TraceFilter(String appName) {
        this(appName, new ClientIpResolver(), false, false, CurrentSpanProvider.NONE);
    }

    /**
     * 创建 trace 过滤器。
     *
     * @param appName 当前应用名称
     * @param clientIpResolver 客户端 IP 与可信代理解析器
     * @param trustIdentityHeaders 是否允许从可信代理透传的身份请求头
     * @param currentSpanProvider 外部追踪系统当前 span 提供者
     */
    public TraceFilter(
            String appName,
            ClientIpResolver clientIpResolver,
            boolean trustIdentityHeaders,
            CurrentSpanProvider currentSpanProvider) {
        this(appName, clientIpResolver, trustIdentityHeaders, false, currentSpanProvider);
    }

    /**
     * 创建支持灰度请求头信任策略的 trace 过滤器。
     *
     * @param appName 当前应用名称
     * @param clientIpResolver 客户端 IP 与可信代理解析器
     * @param trustIdentityHeaders 是否允许从可信代理透传的身份请求头
     * @param trustGrayHeader 是否无条件信任入站灰度请求头
     * @param currentSpanProvider 外部追踪系统当前 span 提供者
     */
    public TraceFilter(
            String appName,
            ClientIpResolver clientIpResolver,
            boolean trustIdentityHeaders,
            boolean trustGrayHeader,
            CurrentSpanProvider currentSpanProvider) {
        this.appName = appName;
        this.clientIpResolver = Objects.requireNonNull(clientIpResolver, "clientIpResolver must not be null");
        this.trustIdentityHeaders = trustIdentityHeaders;
        this.trustGrayHeader = trustGrayHeader;
        this.currentSpanProvider = currentSpanProvider == null ? CurrentSpanProvider.NONE : currentSpanProvider;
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
     * 初始化请求级 trace 上下文并继续执行过滤器链。
     */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (isAsyncDispatch(request)) {
            doFilterAsyncDispatch(request, response, filterChain);
            return;
        }
        try {
            boolean trustedProxy = clientIpResolver.isTrustedProxy(request);
            boolean identityTrusted = trustIdentityHeaders && trustedProxy;
            // tracestate / baggage 会原样转发给所有下游，只接受可信对端传入的值。
            boolean propagationTrusted = trustBaggageHeaders || trustedProxy;
            String tenantId = identityTrusted ? request.getHeader(ChaosHeaders.TENANT_ID) : null;
            String userId = identityTrusted ? request.getHeader(ChaosHeaders.USER_ID) : null;
            Optional<CurrentSpanProvider.SpanIds> externalSpan = currentSpanProvider.currentSpan();
            if (externalSpan.isPresent()) {
                // 引入 Micrometer Tracing 时直接沿用其 span，避免两套 traceId 在 MDC 中互相覆盖。
                TraceContext.start(
                        externalSpan.get().traceId(),
                        externalSpan.get().spanId(),
                        null,
                        propagationTrusted ? request.getHeader(ChaosHeaders.TRACESTATE) : null,
                        propagationTrusted ? request.getHeader(ChaosHeaders.BAGGAGE) : null,
                        tenantId,
                        userId,
                        appName
                );
            } else {
                TraceContext.startServer(
                        request.getHeader(ChaosHeaders.TRACE_ID),
                        request.getHeader(ChaosHeaders.TRACEPARENT),
                        propagationTrusted ? request.getHeader(ChaosHeaders.TRACESTATE) : null,
                        propagationTrusted ? request.getHeader(ChaosHeaders.BAGGAGE) : null,
                        tenantId,
                        userId,
                        appName
                );
            }
            String resolvedTenantId = RequestContext.tenantId();
            if (!resolvedTenantId.isBlank()) {
                request.setAttribute(RequestContextAttributes.TENANT_ID, resolvedTenantId);
            }
            String resolvedUserId = RequestContext.userId();
            if (!resolvedUserId.isBlank()) {
                request.setAttribute(RequestContextAttributes.USER_ID, resolvedUserId);
            }
            if (trustGrayHeader || trustedProxy) {
                String rawGrayTag = request.getHeader(ChaosHeaders.GRAY_TAG);
                if (rawGrayTag != null && !rawGrayTag.isBlank()) {
                    RequestContext.setGrayTag(rawGrayTag);
                    String sanitizedGrayTag = RequestContext.grayTag();
                    if (!sanitizedGrayTag.isBlank()) {
                        request.setAttribute(RequestContextAttributes.GRAY_TAG, sanitizedGrayTag);
                        MdcSupport.putIfNotBlank(MdcKeys.GRAY_TAG, sanitizedGrayTag);
                    }
                }
            }
            MdcSupport.putIfNotBlank(MdcKeys.URI, request.getRequestURI());
            MdcSupport.putIfNotBlank(MdcKeys.IP, clientIpResolver.resolve(request));
            TraceHeaders.current().forEach(response::setHeader);
            request.setAttribute(SNAPSHOT_ATTRIBUTE, TraceContext.capture());
            filterChain.doFilter(request, response);
        } finally {
            TraceContext.clear();
            // 兜底清理租户、数据权限、耗时统计等其他模块注册的 ThreadLocal，防止线程复用串号。
            ContextPropagation.clearAll();
        }
    }

    /**
     * {@code ASYNC} 再派发：恢复首次派发的上下文快照，并补上认证后写入请求属性的用户与租户。
     */
    private void doFilterAsyncDispatch(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Object snapshot = request.getAttribute(SNAPSHOT_ATTRIBUTE);
        // 快照恢复会整体替换 MDC（含首次派发时的非框架字段）；结束时还原进入前的 MDC，
        // 只清框架字段会把快照里的其他字段留在池化线程上
        java.util.Map<String, String> previousMdc = MdcSupport.copy();
        try {
            if (snapshot instanceof TraceContextSnapshot traceSnapshot) {
                TraceContext.restore(traceSnapshot);
                String tenantId = attribute(request, RequestContextAttributes.TENANT_ID);
                if (!tenantId.isBlank()) {
                    RequestContext.setTenantId(tenantId);
                    MdcSupport.putIfNotBlank(MdcKeys.TENANT_ID, RequestContext.tenantId());
                }
                String userId = attribute(request, RequestContextAttributes.USER_ID);
                if (!userId.isBlank()) {
                    RequestContext.setUserId(userId);
                    MdcSupport.putIfNotBlank(MdcKeys.USER_ID, RequestContext.userId());
                }
            }
            filterChain.doFilter(request, response);
        } finally {
            TraceContext.clear();
            ContextPropagation.clearAll();
            MdcSupport.restore(previousMdc);
        }
    }

    private static String attribute(HttpServletRequest request, String name) {
        Object value = request.getAttribute(name);
        return value == null ? "" : value.toString();
    }
}
