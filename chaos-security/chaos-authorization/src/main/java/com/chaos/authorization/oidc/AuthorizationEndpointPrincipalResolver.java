package com.chaos.authorization.oidc;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import org.springframework.security.oauth2.server.authorization.oidc.authentication.OidcLogoutAuthenticationToken;

/**
 * 把业务系统自己的浏览器登录状态（统一登录会话）接到授权端点与 OIDC 登出端点上的 SPI。
 *
 * <p>应用注册该类型的 Bean 后，授权服务器过滤器链在处理 {@code /oauth2/authorize} 与 {@code /connect/logout}
 * 之前调用 {@link #resolve}：返回登录身份时，本次请求按该用户已登录处理（身份只在本次请求内有效，不写入 HTTP 会话）；
 * 返回空时按未登录处理，配置了 {@code chaos.authorization.login-page} 的话浏览器被带到统一登录页。
 * 没有注册 Bean 时过滤器链不做任何改动。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public interface AuthorizationEndpointPrincipalResolver {

    /**
     * 解析当前请求的登录身份。
     *
     * <p>实现方通常读取自己的会话 Cookie，并在这里重新加载用户：账号已停用、租户到期、不允许访问
     * {@code client_id} 指向的应用时返回空。实现不应抛出异常，读取失败应按未登录处理。</p>
     *
     * @param request 当前请求，是授权端点请求还是登出端点请求用 {@link Endpoint} 区分
     * @param endpoint 当前请求命中的端点
     * @return 登录身份；未登录或不放行时为空
     */
    Optional<AuthorizationEndpointPrincipal> resolve(HttpServletRequest request, Endpoint endpoint);

    /**
     * OIDC 登出端点接受了登出请求（{@code id_token_hint} 等已通过校验）之后调用，用来结束统一登录会话、清除 Cookie。
     *
     * <p>在重定向到 {@code post_logout_redirect_uri} 之前调用，响应尚未提交，可以写 {@code Set-Cookie}。
     * 伪造的登出请求通不过校验，不会走到这里。默认不做任何事。</p>
     *
     * @param request 当前请求
     * @param response 当前响应
     * @param logout 已通过校验的登出请求，{@code getIdToken()} 里有 {@code sub} 与 {@code sid}
     */
    default void onLogout(HttpServletRequest request, HttpServletResponse response, OidcLogoutAuthenticationToken logout) {
    }

    /**
     * 登录身份接入的端点。
     */
    enum Endpoint {

        /**
         * 授权端点 {@code /oauth2/authorize}。
         */
        AUTHORIZATION,

        /**
         * OIDC 登出端点 {@code /connect/logout}。
         */
        LOGOUT
    }
}
