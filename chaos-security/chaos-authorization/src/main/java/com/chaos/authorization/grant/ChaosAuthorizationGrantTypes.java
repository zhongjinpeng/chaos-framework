package com.chaos.authorization.grant;

import org.springframework.security.oauth2.core.AuthorizationGrantType;

/**
 * chaos 授权模块内置 grant_type 常量。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ChaosAuthorizationGrantTypes {

    /**
     * 用户名密码登录 grant_type。
     */
    public static final AuthorizationGrantType PASSWORD = new AuthorizationGrantType("password");

    /**
     * 手机号验证码登录 grant_type。
     */
    public static final AuthorizationGrantType SMS_CODE = new AuthorizationGrantType("sms_code");

    /**
     * 邮箱验证码登录：参数 {@code email}、{@code code}。
     *
     * @since 4.3.0
     */
    public static final AuthorizationGrantType EMAIL_CODE = new AuthorizationGrantType("email_code");

    /**
     * 两步验证的第二步：参数 {@code mfa_token}、{@code code}，可选 {@code mfa_method}。不需要在客户端的 grant-types 中声明。
     *
     * @since 4.4.0
     */
    public static final AuthorizationGrantType MFA = new AuthorizationGrantType("mfa");

    /**
     * 外部身份登录：参数 {@code provider} 与身份源要求的凭据。
     *
     * @since 4.4.0
     */
    public static final AuthorizationGrantType EXTERNAL = new AuthorizationGrantType("external");

    private ChaosAuthorizationGrantTypes() {
    }
}
