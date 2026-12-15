package com.chaos.security.context;

import com.chaos.core.context.ContextMdcKeys;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextAttributes;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.security.auth.SecurityUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 将认证用户信息同步到框架请求上下文。
 *
 * <p>资源服务器完成 JWT / Opaque 认证后，后续 MyBatis 多租户、审计字段、日志等能力可以统一从
 * {@link RequestContext} 或 {@link SecurityUtils} 读取用户与租户信息。当认证用户未绑定租户（例如跨租户管理员通过可信网关指定
 * {@code X-Tenant-Id}）或用户标识为空时，保留外层可信代理已写入的上下文值而不将其覆盖为空。</p>
 *
 * <p>请求结束后必须恢复进入过滤器前的上下文：Tomcat 线程会被复用，如果外层没有 {@code TraceFilter}
 * 负责清理（例如关闭了 {@code chaos.web.trace-enabled}），上一个用户的 userId/tenantId 会泄漏给下一个请求。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class SecurityContextRequestFilter extends OncePerRequestFilter {

    /**
     * 当前过滤器只补充非空的用户与租户信息，不负责认证，也不清空前置可信过滤器已解析的租户或用户上下文。
     */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        Optional<RequestContextSnapshot> previous = RequestContext.current();
        Map<String, String> previousMdc = MDC.getCopyOfContextMap();
        try {
            SecurityUtils.currentUser().ifPresent(user -> {
                if (user.userId() != null && !user.userId().isBlank()) {
                    RequestContext.setUserId(user.userId());
                    request.setAttribute(RequestContextAttributes.USER_ID, user.userId());
                    putIfNotBlank(ContextMdcKeys.USER_ID, user.userId());
                }
                if (user.tenantId() != null && !user.tenantId().isBlank()) {
                    RequestContext.setTenantId(user.tenantId());
                    request.setAttribute(RequestContextAttributes.TENANT_ID, user.tenantId());
                    putIfNotBlank(ContextMdcKeys.TENANT_ID, user.tenantId());
                }
            });
            filterChain.doFilter(request, response);
        } finally {
            MDC.clear();
            if (previousMdc != null && !previousMdc.isEmpty()) {
                MDC.setContextMap(previousMdc);
            }
            if (previous.isPresent()) {
                RequestContext.set(previous.get());
            } else {
                RequestContext.clear();
            }
        }
    }

    private static void putIfNotBlank(String key, String value) {
        if (value != null && !value.isBlank()) {
            MDC.put(key, value);
        }
    }
}
