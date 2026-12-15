package com.chaos.security.oauth2;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;

/**
 * 资源服务器认证失败入口：委托给标准 {@link BearerTokenAuthenticationEntryPoint} 输出 RFC 6750
 * {@code WWW-Authenticate} 响应，并统一上报 {@link ChaosMeterNames#SECURITY_AUTH_FAILED}（{@code source="resource-server"}）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosBearerTokenAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final AuthenticationEntryPoint delegate;

    private final ChaosMetrics metrics;

    /**
     * 使用默认 {@link BearerTokenAuthenticationEntryPoint} 与指定治理指标实例创建入口。
     *
     * @param metrics 治理指标上报器，为 {@code null} 时降级为空实现
     */
    public ChaosBearerTokenAuthenticationEntryPoint(ChaosMetrics metrics) {
        this(new BearerTokenAuthenticationEntryPoint(), metrics);
    }

    /**
     * 使用指定委托入口与治理指标实例创建入口。
     *
     * @param delegate 实际写出 401 响应的委托实现
     * @param metrics 治理指标上报器，为 {@code null} 时降级为空实现
     */
    public ChaosBearerTokenAuthenticationEntryPoint(AuthenticationEntryPoint delegate, ChaosMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException) throws IOException, ServletException {
        metrics.increment(
                ChaosMeterNames.SECURITY_AUTH_FAILED,
                ChaosMeterNames.TAG_SOURCE, "resource-server",
                ChaosMeterNames.TAG_REASON, classifyReason(authException));
        delegate.commence(request, response, authException);
    }

    static String classifyReason(AuthenticationException authException) {
        if (authException instanceof InsufficientAuthenticationException) {
            return "missing-token";
        }
        if (authException instanceof InvalidBearerTokenException) {
            return "invalid-token";
        }
        if (authException instanceof AuthenticationServiceException) {
            return "introspection-error";
        }
        return "unauthorized";
    }
}
