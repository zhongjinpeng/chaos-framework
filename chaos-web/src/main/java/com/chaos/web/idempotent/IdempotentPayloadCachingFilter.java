package com.chaos.web.idempotent;

import com.chaos.web.config.ChaosWebProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 幂等请求载荷有界预读过滤器。
 *
 * <p>当开启 {@code chaos.web.idempotent.include-payload-digest=true} 时，对可能触发幂等保护的变更请求
 * （且非 {@code multipart/} 文件上传）包装有界可重读输入流，使 {@link IdempotentInterceptor} 能在不消耗
 * {@code @RequestBody} 流的前提下计算请求体摘要。包装是惰性的：只有幂等拦截器真正需要摘要时才预读请求体，
 * 其他接口不产生额外的内存拷贝。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class IdempotentPayloadCachingFilter extends OncePerRequestFilter {

    private static final Set<String> MUTATING_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final ChaosWebProperties properties;

    /**
     * 创建幂等请求载荷预读过滤器。
     *
     * @param properties Web 配置属性
     */
    public IdempotentPayloadCachingFilter(ChaosWebProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !properties.getIdempotent().isIncludePayloadDigest() || !isCacheableRequest(request);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        HttpServletRequest effectiveRequest = request instanceof BoundedPrefixRequestWrapper
                ? request
                : new BoundedPrefixRequestWrapper(request, properties.getIdempotent().maxPayloadDigestBytes());
        filterChain.doFilter(effectiveRequest, response);
    }

    static boolean isCacheableRequest(HttpServletRequest request) {
        if (request == null || request.getMethod() == null
                || !MUTATING_METHODS.contains(request.getMethod().toUpperCase(Locale.ROOT))) {
            return false;
        }
        String contentType = request.getContentType();
        if (contentType == null || contentType.isBlank()) {
            return false;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);
        if (lower.startsWith("multipart/") || lower.startsWith("application/x-www-form-urlencoded")) {
            return false;
        }
        return lower.contains("json") || lower.startsWith("text/") || lower.contains("xml");
    }
}
