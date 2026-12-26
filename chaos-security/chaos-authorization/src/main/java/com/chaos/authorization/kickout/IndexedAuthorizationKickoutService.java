package com.chaos.authorization.kickout;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.token.JwtRevocationService;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 基于授权会话索引的互踢服务（支持多租户隔离维度，防止跨租户同 {@code userId} 误踢）。
 *
 * <p>该实现适用于 JWT token 模式以及 JDBC/内存授权存储。它通过会话索引定位旧授权，
 * 删除授权记录并写入 JWT 撤销黑名单，从而让旧 access token 尽快失效。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class IndexedAuthorizationKickoutService implements AuthorizationKickoutService {

    private final OAuth2AuthorizationService authorizationService;

    private final AuthorizationSessionRegistry sessionRegistry;

    private final ChaosAuthorizationProperties properties;

    private final AuthorizationTokenRevoker tokenRevoker;

    private final AuditEventPublisher auditEventPublisher;

    /**
     * 创建基于会话索引的互踢服务。
     */
    public IndexedAuthorizationKickoutService(
            OAuth2AuthorizationService authorizationService,
            AuthorizationSessionRegistry sessionRegistry,
            JwtRevocationService revocationService,
            ChaosAuthorizationProperties properties,
            AuditEventPublisher auditEventPublisher) {
        this.authorizationService = authorizationService;
        this.sessionRegistry = sessionRegistry;
        this.properties = properties;
        this.tokenRevoker = new AuthorizationTokenRevoker(revocationService);
        this.auditEventPublisher = auditEventPublisher;
    }

    /**
     * 根据互踢范围定位当前租户用户的旧授权并执行撤销。
     */
    @Override
    public void kickout(LoginUser user, RegisteredClient registeredClient, AuthorizationLoginContext loginContext) {
        kickout(user, registeredClient, loginContext, null);
    }

    /**
     * 根据互踢范围撤销旧授权，跳过刚签发的授权以及比它更新的授权。
     *
     * <p>同一用户并发登录时，较旧的登录不能踢掉较新的登录（见 {@link AuthorizationRecency}），
     * 否则两次登录互相撤销后都会失效。</p>
     */
    @Override
    public void kickout(
            LoginUser user,
            RegisteredClient registeredClient,
            AuthorizationLoginContext loginContext,
            String retainedAuthorizationId) {
        if (!properties.getKickout().isEnabled()) {
            return;
        }
        List<AuthorizationSession> candidates = sessions(user, registeredClient, loginContext).stream()
                .filter(session -> retainedAuthorizationId == null
                        || !retainedAuthorizationId.equals(session.authorizationId()))
                .toList();
        if (candidates.isEmpty()) {
            return;
        }
        OAuth2Authorization retained = retainedAuthorizationId == null
                ? null
                : authorizationService.findById(retainedAuthorizationId);
        candidates.forEach(session -> revokeAndRemove(session, retained));
    }

    /**
     * 记录新授权，供下一次登录互踢时查询。
     */
    @Override
    public void record(
            LoginUser user,
            RegisteredClient registeredClient,
            OAuth2Authorization authorization,
            AuthorizationLoginContext loginContext) {
        if (properties.getKickout().isEnabled()) {
            sessionRegistry.save(authorization);
        }
    }

    private Set<AuthorizationSession> sessions(
            LoginUser user,
            RegisteredClient registeredClient,
            AuthorizationLoginContext loginContext) {
        String tenantId = user.tenantId() == null ? "" : user.tenantId().trim();
        if (sessionRegistry.isTenantIndexed() && !tenantId.isEmpty()) {
            return switch (properties.getKickout().getScope()) {
                case GLOBAL -> sessionRegistry.findByTenantAndPrincipal(tenantId, user.userId());
                case DEVICE -> {
                    if (loginContext == null || !loginContext.hasDeviceId()) {
                        yield sessionRegistry.findByTenantPrincipalAndClient(
                                tenantId, user.userId(), registeredClient.getId());
                    }
                    yield sessionRegistry.findByTenantPrincipalClientAndDevice(
                            tenantId,
                            user.userId(),
                            registeredClient.getId(),
                            loginContext.deviceId()
                    );
                }
                case CLIENT -> sessionRegistry.findByTenantPrincipalAndClient(
                        tenantId, user.userId(), registeredClient.getId());
            };
        }
        Set<AuthorizationSession> raw = switch (properties.getKickout().getScope()) {
            case GLOBAL -> sessionRegistry.findByPrincipal(user.userId());
            case DEVICE -> {
                if (loginContext == null || !loginContext.hasDeviceId()) {
                    yield sessionRegistry.findByPrincipalAndClient(user.userId(), registeredClient.getId());
                }
                yield sessionRegistry.findByPrincipalClientAndDevice(
                        user.userId(),
                        registeredClient.getId(),
                        loginContext.deviceId()
                );
            }
            case CLIENT -> sessionRegistry.findByPrincipalAndClient(user.userId(), registeredClient.getId());
        };
        if (tenantId.isEmpty()) {
            return raw;
        }
        return raw.stream()
                .filter(session -> session.tenantId().isEmpty() || tenantId.equals(session.tenantId()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private void revokeAndRemove(AuthorizationSession session, OAuth2Authorization retained) {
        OAuth2Authorization authorization = authorizationService.findById(session.authorizationId());
        if (authorization != null && retained != null && !AuthorizationRecency.supersededBy(authorization, retained)) {
            return;
        }
        if (authorization == null) {
            tokenRevoker.revokeAccessToken(session);
            sessionRegistry.remove(session);
            return;
        }
        tokenRevoker.revokeAccessToken(authorization);
        authorizationService.remove(authorization);
        sessionRegistry.remove(authorization);
        DerivedAuthorizations.revoke(authorization, authorizationService, sessionRegistry, tokenRevoker);
        auditKickout(session);
    }

    private void auditKickout(AuthorizationSession session) {
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_SESSION_KICKOUT, AuditOutcome.SUCCESS)
                .principalId(session.principalName())
                .tenantId(session.tenantId())
                .clientId(session.registeredClientId())
                .ip(session.ip())
                .attributes(session.auditAttributes())
                .build());
    }
}
