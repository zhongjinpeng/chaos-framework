package com.chaos.authorization.mfa;

import com.chaos.security.api.auth.LoginUser;

/**
 * 一种第二验证因子，例如动态口令、恢复码。
 *
 * @author Michael
 * @since 4.4.0
 */
public interface SecondFactor {

    /**
     * 方式名称，对应请求参数 {@code mfa_method}，例如 {@code totp}。
     */
    String method();

    /**
     * 用户是否已绑定该方式。无法确定时应抛出异常，不能返回 {@code false}，否则会跳过第二步验证。
     */
    boolean isEnrolled(LoginUser user);

    /**
     * 校验验证码。实现必须保证同一个验证码只能成功一次。
     */
    boolean verify(LoginUser user, String code);
}
