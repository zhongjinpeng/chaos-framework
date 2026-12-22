package com.chaos.authorization.mfa;

import com.chaos.security.api.auth.LoginUser;
import java.time.Instant;
import java.util.Objects;

/**
 * 已通过第一步、等待第二步验证的登录。
 *
 * @param id        随机编号，即返回给客户端的 {@code mfa_token}
 * @param user      第一步得到的用户
 * @param clientId  发起登录的客户端，第二步必须由同一客户端提交
 * @param grantType 第一步的登录方式
 * @param expiresAt 过期时间
 *
 * @author Michael
 * @since 4.4.0
 */
public record MfaChallenge(String id, LoginUser user, String clientId, String grantType, Instant expiresAt) {

    public MfaChallenge {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(user, "user");
        Objects.requireNonNull(clientId, "clientId");
        Objects.requireNonNull(grantType, "grantType");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    static String tenant(LoginUser user) {
        return user.tenantId() == null ? "" : user.tenantId();
    }

    @Override
    public String toString() {
        return "MfaChallenge[userId=" + user.userId() + ", clientId=" + clientId + ", grantType=" + grantType + "]";
    }
}
