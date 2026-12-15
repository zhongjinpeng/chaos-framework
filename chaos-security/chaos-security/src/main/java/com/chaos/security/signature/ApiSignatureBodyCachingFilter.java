package com.chaos.security.signature;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * 在 {@code FormContentFilter} 之前缓存开放 API 签名路径的请求体。
 *
 * <p>{@link ApiSignatureFilter} 位于 Spring Security 过滤器链内（order -100），而 Spring Boot 默认的
 * {@code FormContentFilter}（order -9900）会先读走 PUT/PATCH/DELETE 表单请求的请求体，签名过滤器读到空体，
 * 摘要永远对不上。本过滤器只处理签名路径上带齐签名头的请求：读取请求体（不超过 {@code maxBodyBytes}）并包装为
 * 可重复读取、能解析表单参数的请求，签名过滤器直接复用缓存的字节。请求体超限时只做标记，由签名过滤器统一拒绝。</p>
 *
 * <p>自动装配把它排在 chaos-web {@code XssFilter} 之前，使 XSS 包装位于外层，请求体表单参数同样被转义。</p>
 *
 * @author Michael
 * @since 2.0.1
 */
public class ApiSignatureBodyCachingFilter extends OncePerRequestFilter {

    /**
     * 请求体超过上限时写入的请求属性。
     */
    static final String BODY_TOO_LARGE_ATTRIBUTE = ApiSignatureBodyCachingFilter.class.getName() + ".bodyTooLarge";

    private final List<PathPattern> paths;

    private final long maxBodyBytes;

    /**
     * 创建请求体缓存过滤器。
     *
     * @param paths 需要签名的路径，与 {@link ApiSignatureFilter} 一致
     * @param maxBodyBytes 请求体最大字节数
     */
    public ApiSignatureBodyCachingFilter(List<String> paths, long maxBodyBytes) {
        this.paths = paths.stream().map(PathPatternParser.defaultInstance::parse).toList();
        this.maxBodyBytes = maxBodyBytes;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !ApiSignatureFilter.matches(paths, request) || !ApiSignatureFilter.hasSignatureHeaders(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (request.getContentLengthLong() > maxBodyBytes) {
            request.setAttribute(BODY_TOO_LARGE_ATTRIBUTE, Boolean.TRUE);
            filterChain.doFilter(request, response);
            return;
        }
        byte[] body = ApiSignatureFilter.readBody(request.getInputStream(), maxBodyBytes);
        if (body == null) {
            request.setAttribute(BODY_TOO_LARGE_ATTRIBUTE, Boolean.TRUE);
            filterChain.doFilter(request, response);
            return;
        }
        filterChain.doFilter(new CachedBodyHttpServletRequest(request, body), response);
    }
}
