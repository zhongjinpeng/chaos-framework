package com.chaos.authorization.oidc;

import com.chaos.authorization.grant.LoginUserAuthenticationToken;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 在授权端点与 OIDC 登出端点之前，把 {@link AuthorizationEndpointPrincipalResolver} 给出的登录身份放进安全上下文。
 *
 * <p>位于授权服务器过滤器链内部、协议端点过滤器之前。身份只写入本次请求的安全上下文，不调用任何
 * {@code SecurityContextRepository} 保存，因此不依赖过滤器链用的是哪种仓库，也不会产生 HTTP 会话。
 * 请求里已有其他方式建立的登录身份时不覆盖。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class AuthorizationEndpointPrincipalFilter extends OncePerRequestFilter {

    private static final Logger LOGGER = LoggerFactory.getLogger(AuthorizationEndpointPrincipalFilter.class);

    private static final ThreadLocal<AuthorizationEndpointPrincipal> CURRENT = new ThreadLocal<>();

    private final AuthorizationEndpointPrincipalResolver resolver;

    private final String authorizationEndpoint;

    private final String logoutEndpoint;

    private final SecurityContextHolderStrategy securityContextHolderStrategy =
            SecurityContextHolder.getContextHolderStrategy();

    /**
     * 创建过滤器。
     *
     * @param resolver 登录身份解析器
     * @param authorizationEndpoint 授权端点路径，如 {@code /oauth2/authorize}
     * @param logoutEndpoint OIDC 登出端点路径，如 {@code /connect/logout}
     */
    public AuthorizationEndpointPrincipalFilter(
            AuthorizationEndpointPrincipalResolver resolver,
            String authorizationEndpoint,
            String logoutEndpoint) {
        this.resolver = Objects.requireNonNull(resolver, "resolver must not be null");
        this.authorizationEndpoint = Objects.requireNonNull(authorizationEndpoint, "authorizationEndpoint must not be null");
        this.logoutEndpoint = Objects.requireNonNull(logoutEndpoint, "logoutEndpoint must not be null");
    }

    /**
     * 当前请求经解析器得到的登录身份，供同一请求内的授权端点认证提供者读取会话标识与认证时间。
     *
     * @return 登录身份；不在授权端点请求内或未登录时为空
     */
    public static Optional<AuthorizationEndpointPrincipal> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return endpoint(request) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication existing = securityContextHolderStrategy.getContext().getAuthentication();
        if (existing != null && existing.isAuthenticated() && !(existing instanceof AnonymousAuthenticationToken)) {
            chain.doFilter(request, response);
            return;
        }
        Optional<AuthorizationEndpointPrincipal> principal = resolve(request);
        if (principal.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        SecurityContext context = securityContextHolderStrategy.createEmptyContext();
        context.setAuthentication(new LoginUserAuthenticationToken(principal.get().user()));
        securityContextHolderStrategy.setContext(context);
        CURRENT.set(principal.get());
        try {
            chain.doFilter(request, response);
        } finally {
            CURRENT.remove();
        }
    }

    /**
     * 解析器抛出异常时按未登录处理，不放行。
     */
    private Optional<AuthorizationEndpointPrincipal> resolve(HttpServletRequest request) {
        try {
            Optional<AuthorizationEndpointPrincipal> resolved = resolver.resolve(request, endpoint(request));
            return resolved == null ? Optional.empty() : resolved;
        } catch (RuntimeException ex) {
            LOGGER.warn("AuthorizationEndpointPrincipalResolver failed, treating the request as unauthenticated: {}",
                    ex.toString());
            return Optional.empty();
        }
    }

    private AuthorizationEndpointPrincipalResolver.Endpoint endpoint(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (authorizationEndpoint.equals(path)) {
            return AuthorizationEndpointPrincipalResolver.Endpoint.AUTHORIZATION;
        }
        if (logoutEndpoint.equals(path)) {
            return AuthorizationEndpointPrincipalResolver.Endpoint.LOGOUT;
        }
        return null;
    }
}
