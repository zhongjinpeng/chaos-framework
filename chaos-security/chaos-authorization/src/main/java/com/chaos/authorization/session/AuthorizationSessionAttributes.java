package com.chaos.authorization.session;

import java.time.Instant;
import java.util.Optional;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

/**
 * 授权对象内部属性名。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class AuthorizationSessionAttributes {

    /**
     * 登录上下文属性名。
     */
    public static final String LOGIN_CONTEXT = "chaos.authorization.loginContext";

    /**
     * 会话起始时间属性名，值为毫秒时间戳。首次签发令牌时写入，刷新令牌时原样保留。
     *
     * @since 4.4.0
     */
    public static final String SESSION_STARTED_AT = "chaos.authorization.sessionStartedAt";

    /**
     * 统一登录会话标识属性名，授权码流程下由授权端点写入，对应 {@code id_token} 的 {@code sid}。
     *
     * @since 4.4.0
     */
    public static final String SSO_SESSION_ID = "chaos.authorization.ssoSessionId";

    /**
     * 用户完成认证的时间属性名，值为秒级时间戳，对应 {@code id_token} 的 {@code auth_time}。
     *
     * @since 4.4.0
     */
    public static final String AUTH_TIME = "chaos.authorization.authTime";

    /**
     * 来源授权 ID 属性名：这个授权由另一个会话派生（例如换来的委托令牌），来源会话结束时一并撤销。
     *
     * @since 4.4.0
     */
    public static final String PARENT_AUTHORIZATION_ID = "chaos.authorization.parentAuthorizationId";

    private AuthorizationSessionAttributes() {
    }

    /**
     * 读取会话起始时间。
     *
     * <p>本属性上线之前签发的授权没有这个值，返回空；调用方应自行决定退回方式（例如按刷新令牌的签发时间估算）。</p>
     *
     * @param authorization 授权对象，可为 {@code null}
     * @return 会话起始时间
     * @since 4.4.0
     */
    public static Optional<Instant> sessionStartedAt(OAuth2Authorization authorization) {
        Long millis = longAttribute(authorization, SESSION_STARTED_AT);
        return millis == null ? Optional.empty() : Optional.of(Instant.ofEpochMilli(millis));
    }

    /**
     * 读取统一登录会话标识。
     *
     * @param authorization 授权对象，可为 {@code null}
     * @return 统一登录会话标识；不是经统一登录会话签发的授权返回空
     * @since 4.4.0
     */
    public static Optional<String> ssoSessionId(OAuth2Authorization authorization) {
        if (authorization == null) {
            return Optional.empty();
        }
        Object value = authorization.getAttribute(SSO_SESSION_ID);
        return value instanceof String text && !text.isBlank() ? Optional.of(text) : Optional.empty();
    }

    /**
     * 读取来源授权 ID。
     *
     * @param authorization 授权对象，可为 {@code null}
     * @return 来源授权 ID；不是派生的授权返回空
     * @since 4.4.0
     */
    public static Optional<String> parentAuthorizationId(OAuth2Authorization authorization) {
        if (authorization == null) {
            return Optional.empty();
        }
        Object value = authorization.getAttribute(PARENT_AUTHORIZATION_ID);
        return value instanceof String text && !text.isBlank() ? Optional.of(text) : Optional.empty();
    }

    /**
     * 读取用户完成认证的时间。
     *
     * @param authorization 授权对象，可为 {@code null}
     * @return 认证时间
     * @since 4.4.0
     */
    public static Optional<Instant> authTime(OAuth2Authorization authorization) {
        Long seconds = longAttribute(authorization, AUTH_TIME);
        return seconds == null ? Optional.empty() : Optional.of(Instant.ofEpochSecond(seconds));
    }

    /**
     * 数值属性经 Redis / JDBC 存取后可能变成 Integer 或字符串，统一按 long 读取。
     */
    private static Long longAttribute(OAuth2Authorization authorization, String name) {
        if (authorization == null) {
            return null;
        }
        Object value = authorization.getAttribute(name);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }
}
