package com.chaos.authorization.oidc;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

/**
 * 浏览器未登录就访问授权端点时，带到统一登录页，并带上登录后要回到的原授权地址。
 *
 * <p>回跳地址只含本服务内的路径与查询串，不含协议与主机，登录页不需要也不应该接受别的站点的地址。
 * 只对授权端点的 {@code GET} 请求跳转，其余请求交给原来的入口处理（与未配置登录页时相同）。带 {@code prompt=none} 的授权请求不会走到这里，
 * 由授权端点按协议向应用返回 {@code login_required}。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class LoginPageAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final String loginPage;

    private final String returnParameter;

    private final String authorizationEndpoint;

    private final AuthenticationEntryPoint fallback;

    /**
     * 创建登录入口。
     *
     * @param loginPage 统一登录页地址
     * @param returnParameter 携带原授权地址的查询参数名
     * @param authorizationEndpoint 授权端点路径，如 {@code /oauth2/authorize}
     * @param fallback 授权端点之外的请求使用的入口
     */
    public LoginPageAuthenticationEntryPoint(
            String loginPage,
            String returnParameter,
            String authorizationEndpoint,
            AuthenticationEntryPoint fallback) {
        this.loginPage = Objects.requireNonNull(loginPage, "loginPage must not be null");
        this.returnParameter = Objects.requireNonNull(returnParameter, "returnParameter must not be null");
        this.authorizationEndpoint = Objects.requireNonNull(authorizationEndpoint, "authorizationEndpoint must not be null");
        this.fallback = Objects.requireNonNull(fallback, "fallback must not be null");
    }

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException) throws IOException, ServletException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (!"GET".equals(request.getMethod()) || !authorizationEndpoint.equals(path)) {
            fallback.commence(request, response, authException);
            return;
        }
        response.sendRedirect(loginPageUrl(request));
    }

    /**
     * 拼出带回跳地址的登录页地址。
     *
     * @param request 当前请求
     * @return 登录页地址
     */
    String loginPageUrl(HttpServletRequest request) {
        String target = request.getRequestURI()
                + (request.getQueryString() == null ? "" : "?" + request.getQueryString());
        return loginPage + (loginPage.contains("?") ? "&" : "?") + returnParameter + "="
                + URLEncoder.encode(target, StandardCharsets.UTF_8);
    }
}
