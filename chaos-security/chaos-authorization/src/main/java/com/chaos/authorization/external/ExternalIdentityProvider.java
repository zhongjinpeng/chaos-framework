package com.chaos.authorization.external;

import java.util.Map;

/**
 * 外部身份源，例如 LDAP、企业微信、钉钉。业务可以注册自己的实现。
 *
 * @author Michael
 * @since 4.4.0
 */
public interface ExternalIdentityProvider {

    /**
     * 名称，对应请求参数 {@code provider}。
     */
    String name();

    /**
     * 该身份源所属的租户。不为空时只能登录该租户，避免一个企业的账号进入另一个租户。
     */
    default String tenant() {
        return "";
    }

    /**
     * 需要按账号限制失败次数时返回请求中的登录名，例如 LDAP；使用一次性授权码的身份源返回空串。
     */
    default String loginName(Map<String, Object> parameters) {
        return "";
    }

    /**
     * 验证请求中的凭据。
     *
     * @throws org.springframework.security.authentication.BadCredentialsException        凭据无效
     * @throws org.springframework.security.authentication.AuthenticationServiceException 身份源不可用
     */
    ExternalIdentity authenticate(Map<String, Object> parameters);
}
