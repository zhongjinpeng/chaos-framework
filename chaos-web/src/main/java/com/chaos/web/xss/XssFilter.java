package com.chaos.web.xss;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/**
 * 基础 XSS 防护过滤器。
 *
 * <p>通过包装请求对象对参数和请求头做最小 HTML 转义。复杂富文本场景应由业务侧采用专门清洗策略，
 * 或通过 {@code chaos.web.xss-exclude-paths} 配置排除路径。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class XssFilter extends OncePerRequestFilter {

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private static final UrlPathHelper PATH_HELPER = new UrlPathHelper();

    private final List<String> excludePaths;

    public XssFilter() {
        this(List.of());
    }

    public XssFilter(List<String> excludePaths) {
        this.excludePaths = excludePaths == null ? List.of() : List.copyOf(excludePaths);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (isExcluded(request)) {
            filterChain.doFilter(request, response);
        } else {
            filterChain.doFilter(new XssRequestWrapper(request), response);
        }
    }

    private boolean isExcluded(HttpServletRequest request) {
        if (excludePaths.isEmpty()) {
            return false;
        }
        String rawUri = request.getRequestURI();
        if (rawUri == null || rawUri.indexOf(';') >= 0 || rawUri.indexOf('\\') >= 0) {
            return false;
        }
        String lower = rawUri.toLowerCase(Locale.ROOT);
        if (lower.contains("..") || lower.contains("%2e") || lower.contains("%2f")
                || lower.contains("%5c") || lower.contains("%25") || lower.contains("%3b") || lower.contains("%00")) {
            return false;
        }
        String path = PATH_HELPER.getPathWithinApplication(request);
        if (path == null || path.isEmpty() || path.contains("//")) {
            return false;
        }
        for (String pattern : excludePaths) {
            if (PATH_MATCHER.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }
}
