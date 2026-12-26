package com.chaos.authorization.kickout;

import com.chaos.authorization.session.AuthorizationSessionAttributes;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;

/**
 * 撤销由某个会话派生的授权，例如智能体平台用用户令牌换来的委托令牌。
 *
 * <p>派生授权在签发时记下来源（{@link AuthorizationSessionAttributes#PARENT_AUTHORIZATION_ID}），来源会话退出、
 * 被强制下线或被互踢时随之失效。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class DerivedAuthorizations {

    private DerivedAuthorizations() {
    }

    /**
     * 撤销 {@code parent} 派生的全部授权，含多级派生。须在来源授权从存储删除之后调用，
     * 与签发时的复查配合，避免退出与换取同时发生时漏掉。
     *
     * @param parent 已经结束的来源授权
     * @param authorizationService 授权记录存储
     * @param sessionRegistry 会话索引，为 {@code null} 时无法定位派生授权，不处理
     * @param tokenRevoker access token 撤销器，可为 {@code null}
     * @return 撤销的数量
     */
    public static int revoke(OAuth2Authorization parent, OAuth2AuthorizationService authorizationService,
                             AuthorizationSessionRegistry sessionRegistry, AuthorizationTokenRevoker tokenRevoker) {
        if (parent == null || parent.getId() == null || parent.getPrincipalName() == null
                || sessionRegistry == null) {
            return 0;
        }
        Set<AuthorizationSession> sessions = sessionRegistry.findByTenantAndPrincipal(
                AuthorizationSession.resolveTenantId(parent), parent.getPrincipalName());
        if (sessions == null || sessions.isEmpty()) {
            return 0;
        }
        Set<OAuth2Authorization> candidates = new LinkedHashSet<>();
        for (AuthorizationSession session : sessions) {
            OAuth2Authorization candidate = authorizationService.findById(session.authorizationId());
            if (candidate != null && AuthorizationSessionAttributes.parentAuthorizationId(candidate).isPresent()) {
                candidates.add(candidate);
            }
        }
        Set<String> ended = new LinkedHashSet<>(Set.of(parent.getId()));
        int revoked = 0;
        boolean found = true;
        while (found) {
            found = false;
            for (OAuth2Authorization candidate : candidates) {
                String source = AuthorizationSessionAttributes.parentAuthorizationId(candidate).orElseThrow();
                if (ended.contains(source) && ended.add(candidate.getId())) {
                    if (tokenRevoker != null) {
                        tokenRevoker.revokeAccessToken(candidate);
                    }
                    authorizationService.remove(candidate);
                    sessionRegistry.remove(candidate);
                    revoked++;
                    found = true;
                }
            }
        }
        return revoked;
    }
}
