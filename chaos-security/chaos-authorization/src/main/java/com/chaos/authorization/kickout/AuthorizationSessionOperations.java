package com.chaos.authorization.kickout;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.security.api.token.JwtRevocationService;
import java.util.Objects;
import java.util.Set;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;

/**
 * 编程式授权会话查询与按用户/租户强制下线操作门面。
 *
 * <p>适用于账号封禁、密码重置、角色权限回收、租户冻结等需要立即使在途令牌失效的运维与业务场景。
 * 撤销时依次将活跃访问令牌写入 {@link JwtRevocationService} 黑名单、移除授权记录、清理会话索引并发布审计事件。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class AuthorizationSessionOperations {

    private final OAuth2AuthorizationService authorizationService;

    private final AuthorizationSessionRegistry sessionRegistry;

    private final AuthorizationTokenRevoker tokenRevoker;

    private final AuditEventPublisher auditEventPublisher;

    /**
     * 创建不带审计发布器的会话操作组件。
     *
     * @param authorizationService 授权记录服务
     * @param sessionRegistry 会话索引注册表
     * @param jwtRevocationService JWT 黑名单撤销服务
     */
    public AuthorizationSessionOperations(
            OAuth2AuthorizationService authorizationService,
            AuthorizationSessionRegistry sessionRegistry,
            JwtRevocationService jwtRevocationService) {
        this(authorizationService, sessionRegistry, jwtRevocationService, new NoopAuditEventPublisher());
    }

    /**
     * 创建完整的授权会话操作组件。
     *
     * @param authorizationService 授权记录服务
     * @param sessionRegistry 会话索引注册表
     * @param jwtRevocationService JWT 黑名单撤销服务
     * @param auditEventPublisher 审计事件发布器
     */
    public AuthorizationSessionOperations(
            OAuth2AuthorizationService authorizationService,
            AuthorizationSessionRegistry sessionRegistry,
            JwtRevocationService jwtRevocationService,
            AuditEventPublisher auditEventPublisher) {
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService must not be null");
        this.sessionRegistry = Objects.requireNonNull(sessionRegistry, "sessionRegistry must not be null");
        this.tokenRevoker = new AuthorizationTokenRevoker(
                Objects.requireNonNull(jwtRevocationService, "jwtRevocationService must not be null"));
        this.auditEventPublisher = auditEventPublisher == null ? new NoopAuditEventPublisher() : auditEventPublisher;
    }

    /**
     * 按租户和/或用户查询活跃会话摘要。
     *
     * @param tenantId 租户 ID，可为空
     * @param userId 用户 ID，可为空
     * @return 匹配的活跃会话集合
     */
    public Set<AuthorizationSession> findSessions(String tenantId, String userId) {
        return findSessions(tenantId, userId, Integer.MAX_VALUE);
    }

    /**
     * 按租户和/或用户查询活跃会话摘要，最多返回 {@code maxResults} 条。
     *
     * @param tenantId 租户 ID，可为空
     * @param userId 用户 ID，可为空
     * @param maxResults 最大返回条数
     * @return 匹配的活跃会话集合
     */
    public Set<AuthorizationSession> findSessions(String tenantId, String userId, int maxResults) {
        if (maxResults <= 0) {
            return Set.of();
        }
        boolean hasTenant = tenantId != null && !tenantId.isBlank();
        boolean hasUser = userId != null && !userId.isBlank();
        if (hasUser) {
            return hasTenant
                    ? sessionRegistry.findByTenantAndPrincipal(tenantId.trim(), userId.trim(), maxResults)
                    : sessionRegistry.findByPrincipal(userId.trim(), maxResults);
        }
        if (hasTenant) {
            return sessionRegistry.findByTenant(tenantId.trim(), maxResults);
        }
        return Set.of();
    }

    /**
     * 按租户与用户 ID 查询活跃会话摘要。
     *
     * @param tenantId 租户 ID，单租户场景可传空字符串或 {@code null}
     * @param userId 用户 ID
     * @return 活跃会话集合
     */
    public Set<AuthorizationSession> findByUser(String tenantId, String userId) {
        if (userId == null || userId.isBlank()) {
            return Set.of();
        }
        return findSessions(tenantId, userId);
    }

    /**
     * 按租户 ID 查询该租户下全部活跃会话摘要。
     *
     * @param tenantId 租户 ID
     * @return 活跃会话集合
     */
    public Set<AuthorizationSession> findByTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return Set.of();
        }
        return sessionRegistry.findByTenant(tenantId.trim());
    }

    /**
     * 强制指定租户下的指定用户全端下线，并将所有活跃 access token 写入黑名单。
     *
     * @param tenantId 租户 ID，单租户场景可为空
     * @param userId 用户 ID
     * @return 实际撤销的会话数量
     */
    public int revokeByUser(String tenantId, String userId) {
        return revokeByUser(tenantId, userId, "force_offline_user");
    }

    /**
     * 强制指定租户下的指定用户全端下线。
     *
     * @param tenantId 租户 ID，单租户场景可为空
     * @param userId 用户 ID
     * @param reason 审计原因
     * @return 实际撤销的会话数量
     */
    public int revokeByUser(String tenantId, String userId, String reason) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId must not be blank");
        }
        Set<AuthorizationSession> sessions = findByUser(tenantId, userId);
        int count = 0;
        for (AuthorizationSession session : sessions) {
            revokeSession(session, reason);
            count++;
        }
        return count;
    }

    /**
     * 强制指定租户下的全部在线用户下线（适用于租户冻结/停用联动）。
     *
     * @param tenantId 租户 ID
     * @return 实际撤销的会话数量
     */
    public int revokeByTenant(String tenantId) {
        return revokeByTenant(tenantId, "force_offline_tenant");
    }

    /**
     * 强制指定租户下的全部在线用户下线。
     *
     * @param tenantId 租户 ID
     * @param reason 审计原因
     * @return 实际撤销的会话数量
     */
    public int revokeByTenant(String tenantId, String reason) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        Set<AuthorizationSession> sessions = sessionRegistry.findByTenant(tenantId.trim());
        int count = 0;
        for (AuthorizationSession session : sessions) {
            revokeSession(session, reason);
            count++;
        }
        return count;
    }

    /**
     * 按单条授权 ID 精确撤销会话并拉黑对应访问令牌。
     *
     * @param authorizationId 授权 ID
     * @param reason 审计原因
     * @return 找到并撤销时返回 {@code true}
     */
    public boolean revokeByAuthorizationId(String authorizationId, String reason) {
        if (authorizationId == null || authorizationId.isBlank()) {
            return false;
        }
        OAuth2Authorization authorization = authorizationService.findById(authorizationId.trim());
        if (authorization == null) {
            return false;
        }
        AuthorizationSession session = AuthorizationSession.from(authorization);
        tokenRevoker.revokeAccessToken(authorization);
        authorizationService.remove(authorization);
        sessionRegistry.remove(authorization);
        DerivedAuthorizations.revoke(authorization, authorizationService, sessionRegistry, tokenRevoker);
        publishRevokeAudit(session, reason);
        return true;
    }

    private void revokeSession(AuthorizationSession session, String reason) {
        OAuth2Authorization authorization = authorizationService.findById(session.authorizationId());
        if (authorization != null) {
            tokenRevoker.revokeAccessToken(authorization);
            authorizationService.remove(authorization);
            sessionRegistry.remove(authorization);
        } else {
            tokenRevoker.revokeAccessToken(session);
            sessionRegistry.remove(session);
        }
        publishRevokeAudit(session, reason);
    }

    private void publishRevokeAudit(AuthorizationSession session, String reason) {
        String effectiveReason = (reason == null || reason.isBlank()) ? "force_offline" : reason.trim();
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_TOKEN_REVOKE, AuditOutcome.SUCCESS)
                .principalId(session.principalName())
                .tenantId(session.tenantId())
                .clientId(session.registeredClientId())
                .ip(session.ip())
                .reason(effectiveReason)
                .attributes(session.auditAttributes())
                .build());
    }
}
