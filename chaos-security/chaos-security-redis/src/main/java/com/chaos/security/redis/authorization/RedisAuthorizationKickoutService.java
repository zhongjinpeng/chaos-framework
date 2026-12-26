package com.chaos.security.redis.authorization;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.kickout.AuthorizationKickoutService;
import com.chaos.authorization.kickout.AuthorizationRecency;
import com.chaos.authorization.kickout.AuthorizationSession;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.kickout.AuthorizationTokenRevoker;
import com.chaos.authorization.kickout.DerivedAuthorizations;
import com.chaos.authorization.kickout.InMemoryAuthorizationSessionRegistry;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.NoopJwtRevocationService;
import java.util.List;
import java.util.Set;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 基于 Redis 授权存储的互踢服务（支持多租户隔离维度，防止跨租户同 {@code userId} 串号）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisAuthorizationKickoutService implements AuthorizationKickoutService {

    private final RedisOAuth2AuthorizationService authorizationService;

    private final ChaosAuthorizationProperties properties;

    private final AuthorizationTokenRevoker tokenRevoker;

    private final AuditEventPublisher auditEventPublisher;

    private final AuthorizationSessionRegistry sessionRegistry;

    /**
     * 创建 Redis 互踢服务。
     */
    public RedisAuthorizationKickoutService(
            RedisOAuth2AuthorizationService authorizationService,
            ChaosAuthorizationProperties properties) {
        this(authorizationService, properties, new NoopJwtRevocationService(), new NoopAuditEventPublisher());
    }

    /**
     * 创建 Redis 互踢服务。
     */
    public RedisAuthorizationKickoutService(
            RedisOAuth2AuthorizationService authorizationService,
            ChaosAuthorizationProperties properties,
            JwtRevocationService revocationService,
            AuditEventPublisher auditEventPublisher) {
        this(authorizationService, properties, revocationService, auditEventPublisher,
                new InMemoryAuthorizationSessionRegistry());
    }

    /**
     * 创建 Redis 互踢服务，被踢的授权同时从会话注册表移除。
     *
     * @param sessionRegistry 在线会话查询与强制下线使用的会话注册表
     * @since 4.4.0
     */
    public RedisAuthorizationKickoutService(
            RedisOAuth2AuthorizationService authorizationService,
            ChaosAuthorizationProperties properties,
            JwtRevocationService revocationService,
            AuditEventPublisher auditEventPublisher,
            AuthorizationSessionRegistry sessionRegistry) {
        this.authorizationService = authorizationService;
        this.properties = properties;
        this.tokenRevoker = new AuthorizationTokenRevoker(revocationService);
        this.auditEventPublisher = auditEventPublisher;
        this.sessionRegistry = sessionRegistry;
    }

    /**
     * 根据配置范围撤销并删除当前租户用户既有授权。
     */
    @Override
    public void kickout(LoginUser user, RegisteredClient registeredClient, AuthorizationLoginContext loginContext) {
        kickout(user, registeredClient, loginContext, null);
    }

    /**
     * 根据配置范围撤销旧授权，跳过刚签发的授权以及比它更新的授权。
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
        List<String> candidates = authorizationIds(user, registeredClient, loginContext).stream()
                .filter(authorizationId -> !authorizationId.equals(retainedAuthorizationId))
                .toList();
        if (candidates.isEmpty()) {
            return;
        }
        OAuth2Authorization retained = retainedAuthorizationId == null
                ? null
                : authorizationService.findById(retainedAuthorizationId);
        candidates.forEach(authorizationId -> revokeAndRemove(user, registeredClient, authorizationId, retained));
    }

    private Set<String> authorizationIds(
            LoginUser user,
            RegisteredClient registeredClient,
            AuthorizationLoginContext loginContext) {
        String tenantId = user.tenantId() == null ? "" : user.tenantId().trim();
        if (authorizationService.isTenantIndexed() && !tenantId.isEmpty()) {
            return switch (properties.getKickout().getScope()) {
                case GLOBAL -> authorizationService.findIdsByTenantAndPrincipal(tenantId, user.userId());
                case DEVICE -> {
                    if (loginContext == null || !loginContext.hasDeviceId()) {
                        yield authorizationService.findIdsByTenantPrincipalAndClient(
                                tenantId, user.userId(), registeredClient.getId());
                    }
                    yield authorizationService.findIdsByTenantPrincipalClientAndDevice(
                            tenantId,
                            user.userId(),
                            registeredClient.getId(),
                            loginContext.deviceId()
                    );
                }
                case CLIENT -> authorizationService.findIdsByTenantPrincipalAndClient(
                        tenantId, user.userId(), registeredClient.getId());
            };
        }
        return switch (properties.getKickout().getScope()) {
            case GLOBAL -> authorizationService.findIdsByPrincipal(user.userId());
            case DEVICE -> {
                if (loginContext == null || !loginContext.hasDeviceId()) {
                    yield authorizationService.findIdsByPrincipalAndClient(user.userId(), registeredClient.getId());
                }
                yield authorizationService.findIdsByPrincipalClientAndDevice(
                        user.userId(),
                        registeredClient.getId(),
                        loginContext.deviceId()
                );
            }
            case CLIENT -> authorizationService.findIdsByPrincipalAndClient(user.userId(), registeredClient.getId());
        };
    }

    private void revokeAndRemove(
            LoginUser user,
            RegisteredClient registeredClient,
            String authorizationId,
            OAuth2Authorization retained) {
        OAuth2Authorization authorization = authorizationService.findById(authorizationId);
        if (authorization == null) {
            removeStaleIndex(user, registeredClient, authorizationId);
            return;
        }
        if (retained != null && !AuthorizationRecency.supersededBy(authorization, retained)) {
            return;
        }
        String existingTenant = AuthorizationSession.resolveTenantId(authorization);
        String userTenant = user.tenantId() == null ? "" : user.tenantId().trim();
        if (!userTenant.isEmpty() && !existingTenant.isEmpty() && !userTenant.equals(existingTenant)) {
            return;
        }
        tokenRevoker.revokeAccessToken(authorization);
        authorizationService.remove(authorization);
        sessionRegistry.remove(authorization);
        DerivedAuthorizations.revoke(authorization, authorizationService, sessionRegistry, tokenRevoker);
        AuthorizationSession session = AuthorizationSession.from(authorization);
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_SESSION_KICKOUT, AuditOutcome.SUCCESS)
                .principalId(user.userId())
                .tenantId(user.tenantId())
                .clientId(registeredClient.getId())
                .ip(session.ip())
                .attributes(session.auditAttributes())
                .build());
    }

    private void removeStaleIndex(LoginUser user, RegisteredClient registeredClient, String authorizationId) {
        String clientId = properties.getKickout().getScope() == ChaosAuthorizationProperties.Scope.CLIENT
                ? registeredClient.getId()
                : null;
        String tenantId = user.tenantId() == null ? "" : user.tenantId().trim();
        sessionRegistry.remove(tenantId, user.userId(), clientId, authorizationId);
        if (authorizationService.isTenantIndexed() && !tenantId.isEmpty()) {
            authorizationService.removePrincipalIndex(tenantId, user.userId(), clientId, authorizationId);
            return;
        }
        authorizationService.removePrincipalIndex(user.userId(), clientId, authorizationId);
    }
}
