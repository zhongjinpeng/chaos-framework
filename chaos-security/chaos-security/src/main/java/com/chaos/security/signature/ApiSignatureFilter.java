package com.chaos.security.signature;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.core.result.ApiResultJson;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.signature.ApiCredential;
import com.chaos.security.api.signature.ApiSignatureErrorCode;
import com.chaos.security.api.signature.ApiSignatureVerifier;
import com.chaos.security.api.signature.ApiSignatures;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.server.PathContainer;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * 资源服务器上的开放 API 签名校验过滤器。
 *
 * <p>只处理配置的路径：签名通过后以 {@code LoginUser(userId = "app:" + appKey)} 写入安全上下文，
 * 后续的认证要求、{@code @RequireAccess}、租户上下文与普通登录用户一致；签名失败直接返回 401、
 * 发布审计事件并上报治理指标，不进入业务代码。其余路径原样放行，交给 Bearer token 认证。</p>
 *
 * <p>请求体会被完整读入内存以计算摘要（上限 {@code maxBodyBytes}），随后包装为可重复读取的请求交给后续过滤器。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ApiSignatureFilter extends OncePerRequestFilter {

    /**
     * 调用方的用户 ID 前缀，便于在审计与日志中区分开放 API 调用和登录用户。
     */
    public static final String APP_USER_PREFIX = "app:";

    private final ApiSignatureVerifier verifier;

    private final List<PathPattern> paths;

    private final long maxBodyBytes;

    private final AuditEventPublisher auditEventPublisher;

    private final ChaosMetrics metrics;

    private final MessageSource messageSource;

    /**
     * 创建过滤器。
     *
     * @param verifier 签名校验器
     * @param paths 需要签名的路径
     * @param maxBodyBytes 请求体最大字节数
     */
    public ApiSignatureFilter(ApiSignatureVerifier verifier, List<String> paths, long maxBodyBytes) {
        this(verifier, paths, maxBodyBytes, null, null, null);
    }

    /**
     * 创建带审计事件发布能力的签名校验过滤器。
     *
     * @param verifier 签名校验器
     * @param paths 需要签名的路径
     * @param maxBodyBytes 请求体最大字节数
     * @param auditEventPublisher 审计事件发布器，可为 {@code null}
     */
    public ApiSignatureFilter(
            ApiSignatureVerifier verifier,
            List<String> paths,
            long maxBodyBytes,
            AuditEventPublisher auditEventPublisher) {
        this(verifier, paths, maxBodyBytes, auditEventPublisher, null, null);
    }

    /**
     * 创建带审计事件与治理指标上报能力的签名校验过滤器。
     *
     * @param verifier 签名校验器
     * @param paths 需要签名的路径
     * @param maxBodyBytes 请求体最大字节数
     * @param auditEventPublisher 审计事件发布器，可为 {@code null}
     * @param metrics 治理指标上报器，可为 {@code null}
     */
    public ApiSignatureFilter(
            ApiSignatureVerifier verifier,
            List<String> paths,
            long maxBodyBytes,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics) {
        this(verifier, paths, maxBodyBytes, auditEventPublisher, metrics, null);
    }

    /**
     * 创建带审计事件、治理指标与国际化文案解析能力的签名校验过滤器。
     *
     * @param verifier 签名校验器
     * @param paths 需要签名的路径
     * @param maxBodyBytes 请求体最大字节数
     * @param auditEventPublisher 审计事件发布器，可为 {@code null}
     * @param metrics 治理指标上报器，可为 {@code null}
     * @param messageSource 国际化消息源，可为 {@code null}（为 {@code null} 时回退错误码默认英文文案）
     */
    public ApiSignatureFilter(
            ApiSignatureVerifier verifier,
            List<String> paths,
            long maxBodyBytes,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics,
            MessageSource messageSource) {
        this.verifier = Objects.requireNonNull(verifier, "verifier must not be null");
        this.paths = paths.stream().map(PathPatternParser.defaultInstance::parse).toList();
        this.maxBodyBytes = maxBodyBytes;
        this.auditEventPublisher = auditEventPublisher;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.messageSource = messageSource;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !matches(paths, request);
    }

    /**
     * 判断请求是否落在需要签名的路径内（按去掉 context-path 的原始 URI 匹配）。
     */
    static boolean matches(List<PathPattern> patterns, HttpServletRequest request) {
        PathContainer path = PathContainer.parsePath(request.getRequestURI().substring(request.getContextPath().length()));
        return patterns.stream().anyMatch(pattern -> pattern.matches(path));
    }

    /**
     * 是否携带全部签名请求头。
     */
    static boolean hasSignatureHeaders(HttpServletRequest request) {
        return !isBlank(request.getHeader(ChaosHeaders.APP_KEY))
                && !isBlank(request.getHeader(ChaosHeaders.TIMESTAMP))
                && !isBlank(request.getHeader(ChaosHeaders.NONCE))
                && !isBlank(request.getHeader(ChaosHeaders.SIGNATURE));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        String appKey = request.getHeader(ChaosHeaders.APP_KEY);
        String timestamp = request.getHeader(ChaosHeaders.TIMESTAMP);
        String nonce = request.getHeader(ChaosHeaders.NONCE);
        String signature = request.getHeader(ChaosHeaders.SIGNATURE);
        // 先校验必需签名头齐全，避免未认证请求驱动大请求体读取与 SHA-256 哈希放大消耗。
        if (isBlank(appKey) || isBlank(timestamp) || isBlank(nonce) || isBlank(signature)) {
            ApiSignatureVerifier.Result missingResult = verifier.verify(new ApiSignatureVerifier.SignedRequest(
                    request.getMethod(), path, request.getQueryString(),
                    appKey, timestamp, nonce, signature, ""));
            reject(request, response, path, appKey, missingResult.errorCode(), missingResult.errorCode().code());
            return;
        }
        long declaredLength = request.getContentLengthLong();
        if (declaredLength > maxBodyBytes) {
            reject(request, response, path, appKey, ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED, "body_too_large");
            return;
        }
        if (request.getAttribute(ApiSignatureBodyCachingFilter.BODY_TOO_LARGE_ATTRIBUTE) != null) {
            reject(request, response, path, appKey, ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED, "body_too_large");
            return;
        }
        // 外层 ApiSignatureBodyCachingFilter 已在 FormContentFilter 之前缓存了请求体时直接复用，
        // 否则 PUT/PATCH/DELETE 表单请求的请求体已被 FormContentFilter 读走，摘要永远对不上。
        CachedBodyHttpServletRequest cached = findCached(request);
        byte[] body;
        HttpServletRequest downstream;
        if (cached != null) {
            body = cached.body();
            downstream = request;
        } else {
            body = readBody(request.getInputStream());
            if (body == null) {
                reject(request, response, path, appKey, ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED, "body_too_large");
                return;
            }
            downstream = new CachedBodyHttpServletRequest(request, body);
        }
        if (!ApiSignatures.isWellFormedQuery(request.getQueryString())) {
            // 畸形查询串（如 ?a=%zz）是请求无效，不是校验服务故障：返回 401，不打错误堆栈，避免被用来刷 503 告警。
            reject(request, response, path, appKey, ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED,
                    "malformed_query");
            return;
        }
        ApiSignatureVerifier.Result result;
        try {
            result = verifier.verify(new ApiSignatureVerifier.SignedRequest(
                    request.getMethod(), path, request.getQueryString(),
                    appKey, timestamp, nonce, signature,
                    ApiSignatures.sha256Hex(body)));
        } catch (RuntimeException ex) {
            // 凭据或 nonce 存储（如 Redis）故障属于基础设施问题，返回 503 而不是 500 或 401。
            logger.error("API signature verification unavailable", ex);
            writeUnavailable(response);
            return;
        }
        if (!result.passed()) {
            reject(request, response, path, appKey, result.errorCode(), result.errorCode().code());
            return;
        }
        SecurityContextHolder.getContext().setAuthentication(authentication(result.credential()));
        filterChain.doFilter(downstream, response);
    }

    private static CachedBodyHttpServletRequest findCached(ServletRequest request) {
        ServletRequest current = request;
        while (current != null) {
            if (current instanceof CachedBodyHttpServletRequest cached) {
                return cached;
            }
            current = current instanceof ServletRequestWrapper wrapper ? wrapper.getRequest() : null;
        }
        return null;
    }

    private static void writeUnavailable(HttpServletResponse response) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        response.getWriter().write(ApiResultJson.failure(CommonErrorCode.SERVICE_UNAVAILABLE,
                CommonErrorCode.SERVICE_UNAVAILABLE.message(),
                RequestContext.current().map(RequestContextSnapshot::traceId).orElse(null)));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private void reject(
            HttpServletRequest request,
            HttpServletResponse response,
            String path,
            String appKey,
            ApiSignatureErrorCode errorCode,
            String reason) throws IOException {
        metrics.increment(
                ChaosMeterNames.SECURITY_AUTH_FAILED,
                ChaosMeterNames.TAG_SOURCE, "resource-server",
                ChaosMeterNames.TAG_REASON, "invalid-signature");
        if (auditEventPublisher != null) {
            String normalizedAppKey = sanitizeAuditValue(appKey);
            Map<String, String> attributes = new LinkedHashMap<>();
            attributes.put("errorCode", errorCode.code());
            attributes.put("method", request.getMethod() == null ? "" : request.getMethod());
            if (!normalizedAppKey.isEmpty()) {
                attributes.put("appKey", normalizedAppKey);
            }
            auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_LOGIN_FAILURE, AuditOutcome.DENIED)
                    .principalId(normalizedAppKey.isEmpty() ? "" : APP_USER_PREFIX + normalizedAppKey)
                    .uri(path == null ? "" : path)
                    .reason(reason)
                    .attributes(Map.copyOf(attributes))
                    .build());
        }
        writeError(request, response, errorCode);
    }

    private static String sanitizeAuditValue(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }

    private UsernamePasswordAuthenticationToken authentication(ApiCredential credential) {
        LoginUser loginUser = new LoginUser(APP_USER_PREFIX + credential.appKey(), credential.appKey(),
                credential.tenantId(), Set.of("api-client"), credential.permissions());
        List<GrantedAuthority> authorities = new ArrayList<>();
        authorities.add(new SimpleGrantedAuthority("ROLE_api-client"));
        credential.permissions().forEach(permission -> authorities.add(new SimpleGrantedAuthority(permission)));
        return UsernamePasswordAuthenticationToken.authenticated(loginUser, null, authorities);
    }

    /**
     * 读取请求体；超过上限返回 {@code null}（未声明 Content-Length 的分块请求也受上限约束）。
     */
    private byte[] readBody(InputStream input) throws IOException {
        return readBody(input, maxBodyBytes);
    }

    /**
     * 最多读取 {@code maxBodyBytes + 1} 字节；超过上限返回 {@code null}。
     */
    static byte[] readBody(InputStream input, long maxBodyBytes) throws IOException {
        byte[] body = input.readNBytes((int) Math.min(maxBodyBytes + 1, Integer.MAX_VALUE - 8));
        return body.length > maxBodyBytes ? null : body;
    }

    private void writeError(
            HttpServletRequest request,
            HttpServletResponse response,
            ApiSignatureErrorCode errorCode) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        response.getWriter().write(ApiResultJson.failure(errorCode, resolveMessage(request, errorCode),
                RequestContext.current().map(RequestContextSnapshot::traceId).orElse(null)));
    }

    private String resolveMessage(HttpServletRequest request, ApiSignatureErrorCode errorCode) {
        if (messageSource == null) {
            return errorCode.message();
        }
        String key = errorCode.messageKey();
        if (key == null || key.isBlank()) {
            return errorCode.message();
        }
        Locale locale = resolveLocale(request);
        try {
            String resolved = messageSource.getMessage(key, null, null, locale);
            return (resolved == null || resolved.isBlank()) ? errorCode.message() : resolved;
        } catch (RuntimeException ex) {
            return errorCode.message();
        }
    }

    private static Locale resolveLocale(HttpServletRequest request) {
        if (LocaleContextHolder.getLocaleContext() != null) {
            return LocaleContextHolder.getLocale();
        }
        if (request != null && request.getHeader("Accept-Language") != null) {
            Locale requestLocale = request.getLocale();
            if (requestLocale != null) {
                return requestLocale;
            }
        }
        return LocaleContextHolder.getLocale();
    }
}
