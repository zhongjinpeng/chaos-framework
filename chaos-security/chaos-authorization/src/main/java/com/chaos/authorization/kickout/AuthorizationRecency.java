package com.chaos.authorization.kickout;

import java.time.Instant;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

/**
 * 互踢时判断授权先后顺序的工具。
 *
 * <p>同一用户并发登录时，两次登录都先保存授权、再执行互踢。如果互踢只跳过“自己”，A 会踢掉 B、B 也会踢掉 A，
 * 两个新会话都失效。按 access token 签发时间（相同时按授权 ID 字典序）排出唯一的先后顺序，互踢只撤销
 * 严格早于保留授权的会话：较新的登录不会被较旧的登录踢掉，并发登录最终只保留最新的一个。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class AuthorizationRecency {

    private AuthorizationRecency() {
    }

    /**
     * 判断候选授权是否应被保留授权踢掉。
     *
     * <p>保留授权缺失或没有签发时间时无法比较，保持原有行为（除保留授权外全部踢掉）；
     * 候选授权没有签发时间时视为更早的历史授权。</p>
     *
     * @param candidate 待互踢的既有授权
     * @param retained 刚签发、需要保留的授权，可为 {@code null}
     * @return 候选授权严格早于保留授权（或无法比较）时返回 {@code true}
     */
    public static boolean supersededBy(OAuth2Authorization candidate, OAuth2Authorization retained) {
        if (candidate == null) {
            return false;
        }
        if (retained == null) {
            return true;
        }
        if (retained.getId().equals(candidate.getId())) {
            return false;
        }
        Instant retainedIssuedAt = issuedAt(retained);
        if (retainedIssuedAt == null) {
            return true;
        }
        Instant candidateIssuedAt = issuedAt(candidate);
        if (candidateIssuedAt == null) {
            return true;
        }
        int order = candidateIssuedAt.compareTo(retainedIssuedAt);
        if (order != 0) {
            return order < 0;
        }
        return candidate.getId().compareTo(retained.getId()) < 0;
    }

    private static Instant issuedAt(OAuth2Authorization authorization) {
        OAuth2Authorization.Token<OAuth2AccessToken> accessToken = authorization.getAccessToken();
        return accessToken == null ? null : accessToken.getToken().getIssuedAt();
    }
}
