package com.chaos.authorization.email;

/**
 * 在客户端认证之后检查租户是否允许发送登录验证码。
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface EmailCodeSendPolicy {
    boolean allowEmailCode(String clientId, String tenant);
}
