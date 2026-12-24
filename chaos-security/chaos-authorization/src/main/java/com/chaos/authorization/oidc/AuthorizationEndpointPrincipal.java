package com.chaos.authorization.oidc;

import com.chaos.security.api.auth.LoginUser;
import java.time.Instant;
import java.util.Objects;

/**
 * 授权端点上已登录的用户，由 {@link AuthorizationEndpointPrincipalResolver} 给出。
 *
 * @param user 登录用户，授权码换出的令牌以它为主体
 * @param sessionId 统一登录会话的对外标识，写入 {@code id_token} 的 {@code sid} 与后端通道登出的
 *                  {@code logout_token}，可为空（不写 {@code sid}）。会被接入的应用看到，
 *                  不能是 Cookie 里的会话凭据本身，应使用它的摘要或另行生成的标识
 * @param authenticatedAt 用户完成认证的时间，写入 {@code id_token} 的 {@code auth_time}，可为 {@code null}
 * @author Michael
 * @since 4.4.0
 */
public record AuthorizationEndpointPrincipal(LoginUser user, String sessionId, Instant authenticatedAt) {

    public AuthorizationEndpointPrincipal {
        Objects.requireNonNull(user, "user must not be null");
        sessionId = sessionId == null ? "" : sessionId.trim();
    }

    /**
     * 只有用户、没有会话信息的登录身份。
     *
     * @param user 登录用户
     * @return 登录身份
     */
    public static AuthorizationEndpointPrincipal of(LoginUser user) {
        return new AuthorizationEndpointPrincipal(user, "", null);
    }
}
