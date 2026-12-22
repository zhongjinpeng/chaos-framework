package com.chaos.authorization.mfa;

import com.chaos.security.api.auth.LoginUser;

/**
 * 决定一次登录是否需要第二步验证。业务可以按角色、租户或来源网络提供自己的实现。
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface SecondFactorPolicy {

    /**
     * 第一步验证通过后调用。
     *
     * @param user      用户
     * @param grantType 第一步使用的登录方式
     * @param clientId  客户端
     */
    Decision decide(LoginUser user, String grantType, String clientId);

    /**
     * 决定。
     */
    enum Decision {
        /** 不需要。 */
        SKIP,
        /** 用户绑定了就需要。 */
        WHEN_ENROLLED,
        /** 必须验证，没有绑定时拒绝登录。 */
        REQUIRED
    }
}
