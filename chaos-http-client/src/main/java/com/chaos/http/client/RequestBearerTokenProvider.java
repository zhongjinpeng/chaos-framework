package com.chaos.http.client;

import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 从当前请求或跨线程传播上下文转发 Bearer 令牌；用于服务间调用保留用户身份。
 *
 * <p>在 Servlet 请求线程内优先从 {@link RequestContextHolder} 提取 {@code Authorization: Bearer ...}；
 * 当请求通过 {@code @Async}（{@code TraceContextTaskDecorator} / {@link ContextPropagation}）切换至异步工作线程时，
 * 注册在 {@link ContextPropagation} 中的访问器会在任务提交瞬间从请求线程捕获 Bearer 令牌并在工作线程恢复、执行后自动清理，
 * 避免异步出站 Feign / RestClient 调用丢失当前用户令牌。</p>
 *
 * <p>不缓存长期令牌，{@link #invalidate()} 不产生副作用。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class RequestBearerTokenProvider implements ServiceTokenProvider {

    private static final ThreadLocal<String> PROPAGATED_TOKEN = new ThreadLocal<>();

    private static final ContextAccessor<String> ACCESSOR = new ContextAccessor<>() {
        @Override
        public String capture() {
            String requestToken = resolveServletRequestToken();
            if (requestToken != null && !requestToken.isBlank()) {
                return requestToken;
            }
            return PROPAGATED_TOKEN.get();
        }

        @Override
        public Scope restore(String snapshot) {
            String previous = PROPAGATED_TOKEN.get();
            if (snapshot == null || snapshot.isBlank()) {
                PROPAGATED_TOKEN.remove();
            } else {
                PROPAGATED_TOKEN.set(snapshot);
            }
            return () -> {
                if (previous == null || previous.isBlank()) {
                    PROPAGATED_TOKEN.remove();
                } else {
                    PROPAGATED_TOKEN.set(previous);
                }
            };
        }

        @Override
        public void clear() {
            PROPAGATED_TOKEN.remove();
        }
    };

    static {
        ContextPropagation.register(ACCESSOR);
    }

    /**
     * 触发类初始化以确保跨线程令牌传播访问器已在 {@link ContextPropagation} 注册。
     */
    public static void registerContextPropagation() {
        // 触发 static 块完成 ContextPropagation.register(ACCESSOR)。
    }

    /**
     * 显式在当前线程作用域内绑定待透传的 Bearer 令牌（适用于非 RequestContextHolder 入口或测试）。
     *
     * @param token Bearer 令牌（不含 {@code Bearer } 前缀，若包含则自动剥离）
     * @return 关闭时恢复原线程状态的 {@link ContextAccessor.Scope}
     */
    public static ContextAccessor.Scope withToken(String token) {
        return ACCESSOR.restore(normalizeBearer(token));
    }

    /**
     * 从指定 Servlet 请求提取 Bearer 令牌。
     *
     * @param request HTTP 请求
     * @return 去除了 {@code Bearer } 前缀的令牌；不存在时返回 {@code null}
     */
    public static String extractBearerToken(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        return extractStrictBearer(request.getHeader(HttpHeaders.AUTHORIZATION));
    }

    @Override
    public String token() {
        String servletToken = resolveServletRequestToken();
        if (servletToken != null && !servletToken.isBlank()) {
            return servletToken;
        }
        return PROPAGATED_TOKEN.get();
    }

    @Override
    public void invalidate() {
        // 转发模式没有可刷新的缓存令牌。
    }

    private static String resolveServletRequestToken() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes servlet)) {
            return null;
        }
        return extractBearerToken(servlet.getRequest());
    }

    /**
     * 仅提取严格以 {@code Bearer } 开头的令牌，拒绝 {@code Basic ...} 等其他认证方案避免凭证泄露至下游。
     */
    private static String extractStrictBearer(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        String trimmed = authorization.trim();
        if (!trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String value = trimmed.substring(7).trim();
        return value.isEmpty() ? null : value;
    }

    private static String normalizeBearer(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        String trimmed = authorization.trim();
        if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String value = trimmed.substring(7).trim();
            return value.isEmpty() ? null : value;
        }
        return trimmed;
    }
}
