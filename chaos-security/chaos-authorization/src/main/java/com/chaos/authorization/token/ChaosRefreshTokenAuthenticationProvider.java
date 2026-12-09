package com.chaos.authorization.token;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditAttributes;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.core.RejectingChaosAuthorizationUserService;
import com.chaos.authorization.grant.LoginUserAuthenticationToken;
import com.chaos.authorization.kickout.AuthorizationSession;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.kickout.AuthorizationTokenRevoker;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.NoopJwtRevocationService;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.util.ReflectionUtils;

/**
 * 增强 refresh_token 认证提供者。
 *
 * <p>官方 Provider 负责 OAuth2 标准校验、access token 重新签发和 refresh token 轮换。
 * 本实现额外提供：</p>
 * <ul>
 *     <li>通过 {@link ChaosAuthorizationUserService#loadByUserId(String, String)} 在刷新时重载用户最新状态、角色与权限（账号禁用则拒绝刷新）；</li>
 *     <li>通过可插拔 {@link RefreshTokenTombstoneStore}（支持 Redis 多节点共享）记录已轮换令牌墓碑；</li>
 *     <li>检测到已轮换 refresh token 被重放时，撤销整个授权家族并同步将活跃访问令牌写入 {@link JwtRevocationService} 黑名单。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosRefreshTokenAuthenticationProvider implements AuthenticationProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosRefreshTokenAuthenticationProvider.class);

    private final OAuth2AuthorizationService authorizationService;

    private final AuthorizationSessionRegistry sessionRegistry;

    private final AuthorizationTokenRevoker tokenRevoker;

    private final ChaosAuthorizationUserService userService;

    private final RefreshTokenTombstoneStore tombstoneStore;

    private final AuditEventPublisher auditEventPublisher;

    private final ChaosAuthorizationProperties properties;

    private final ThreadLocal<OAuth2Authorization> refreshedAuthorizationOverride = new ThreadLocal<>();

    private final OAuth2RefreshTokenAuthenticationProvider delegate;

    /**
     * 创建使用本地重放墓碑、不重载用户状态且不联动 JWT 黑名单的 refresh_token Provider，适用于单实例与测试。
     */
    public ChaosRefreshTokenAuthenticationProvider(
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            AuthorizationSessionRegistry sessionRegistry,
            AuditEventPublisher auditEventPublisher,
            ChaosAuthorizationProperties properties) {
        this(
                authorizationService,
                tokenGenerator,
                sessionRegistry,
                new NoopJwtRevocationService(),
                null,
                new InMemoryRefreshTokenTombstoneStore(properties.getRefreshToken().getMaxLocalTombstones()),
                auditEventPublisher,
                properties
        );
    }

    /**
     * 创建包含用户状态刷新、跨节点重放墓碑与 JWT 黑名单联动的完整 refresh_token Provider。
     *
     * @param authorizationService 授权记录服务
     * @param tokenGenerator 令牌生成器
     * @param sessionRegistry 会话索引注册表
     * @param jwtRevocationService JWT 黑名单撤销服务
     * @param userService 业务用户身份服务，可为 {@code null}
     * @param tombstoneStore 已轮换 refresh token 墓碑存储，可为 {@code null}
     * @param auditEventPublisher 审计事件发布器
     * @param properties 授权服务器配置属性
     */
    public ChaosRefreshTokenAuthenticationProvider(
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            AuthorizationSessionRegistry sessionRegistry,
            JwtRevocationService jwtRevocationService,
            ChaosAuthorizationUserService userService,
            RefreshTokenTombstoneStore tombstoneStore,
            AuditEventPublisher auditEventPublisher,
            ChaosAuthorizationProperties properties) {
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService must not be null");
        this.sessionRegistry = sessionRegistry;
        this.tokenRevoker = new AuthorizationTokenRevoker(
                jwtRevocationService == null ? new NoopJwtRevocationService() : jwtRevocationService);
        this.userService = userService;
        if (userService != null && !(userService instanceof RejectingChaosAuthorizationUserService)
                && !reloadsUser(userService)) {
            LOGGER.warn("{} does not override loadByUserId: refresh_token keeps the roles and permissions captured at "
                    + "login, and disabled accounts can still refresh. Override loadByUserId to reload the user.",
                    AopUtils.getTargetClass(userService).getName());
        }
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.tombstoneStore = tombstoneStore == null
                ? new InMemoryRefreshTokenTombstoneStore(properties.getRefreshToken().getMaxLocalTombstones())
                : tombstoneStore;
        this.auditEventPublisher = auditEventPublisher;
        this.delegate = new OAuth2RefreshTokenAuthenticationProvider(
                new OverridableAuthorizationService(authorizationService, refreshedAuthorizationOverride),
                tokenGenerator
        );
    }

    /**
     * 刷新 token，并在成功或重放嫌疑时记录审计与更新会话。
     */
    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        OAuth2RefreshTokenAuthenticationToken refreshAuthentication =
                (OAuth2RefreshTokenAuthenticationToken) authentication;
        OAuth2Authorization previousAuthorization = authorizationService.findByToken(
                refreshAuthentication.getRefreshToken(),
                OAuth2TokenType.REFRESH_TOKEN
        );
        OAuth2Authorization effectivePrevious = isClientAuthorizedFor(refreshAuthentication, previousAuthorization)
                ? refreshUserPrincipalIfAvailable(previousAuthorization)
                : previousAuthorization;
        if (effectivePrevious != null && effectivePrevious != previousAuthorization) {
            refreshedAuthorizationOverride.set(effectivePrevious);
        }
        try {
            Authentication result = delegate.authenticate(authentication);
            auditSuccess(result, effectivePrevious);
            refreshSessionIndex(result);
            return result;
        } catch (OAuth2AuthenticationException ex) {
            auditReplayIfNecessary(refreshAuthentication, previousAuthorization, ex);
            throw ex;
        } finally {
            refreshedAuthorizationOverride.remove();
        }
    }

    /**
     * 仅处理 refresh_token 请求。
     */
    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2RefreshTokenAuthenticationToken.class.isAssignableFrom(authentication);
    }

    private boolean isClientAuthorizedFor(
            OAuth2RefreshTokenAuthenticationToken refreshAuthentication,
            OAuth2Authorization authorization) {
        if (authorization == null) {
            return false;
        }
        OAuth2ClientAuthenticationToken clientAuth = clientAuthentication(refreshAuthentication);
        if (clientAuth == null || clientAuth.getRegisteredClient() == null) {
            return false;
        }
        return Objects.equals(clientAuth.getRegisteredClient().getId(), authorization.getRegisteredClientId());
    }

    /**
     * 业务实现是否覆盖了 {@link ChaosAuthorizationUserService#loadByUserId(String, String)}。
     */
    static boolean reloadsUser(ChaosAuthorizationUserService userService) {
        Method method = ReflectionUtils.findMethod(
                AopUtils.getTargetClass(userService), "loadByUserId", String.class, String.class);
        return method != null && method.getDeclaringClass() != ChaosAuthorizationUserService.class;
    }

    private OAuth2Authorization refreshUserPrincipalIfAvailable(OAuth2Authorization previousAuthorization) {
        if (previousAuthorization == null || userService == null) {
            return previousAuthorization;
        }
        String tenantId = AuthorizationSession.resolveTenantId(previousAuthorization);
        String userId = previousAuthorization.getPrincipalName();
        Object principalAttr = previousAuthorization.getAttribute(Principal.class.getName());
        if (principalAttr instanceof LoginUserAuthenticationToken authToken && authToken.getPrincipal() != null) {
            userId = authToken.getPrincipal().userId();
            if (authToken.getPrincipal().tenantId() != null && !authToken.getPrincipal().tenantId().isBlank()) {
                tenantId = authToken.getPrincipal().tenantId();
            }
        }
        if (userId == null || userId.isBlank()) {
            return previousAuthorization;
        }
        Optional<LoginUser> reloaded;
        try {
            reloaded = userService.loadByUserId(tenantId, userId);
        } catch (OAuth2AuthenticationException ex) {
            throw ex;
        } catch (AuthenticationException ex) {
            throw new OAuth2AuthenticationException(
                    new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT, ex.getMessage(), null), ex);
        }
        if (reloaded == null || reloaded.isEmpty()) {
            return previousAuthorization;
        }
        LoginUser latestUser = reloaded.get();
        return OAuth2Authorization.from(previousAuthorization)
                .principalName(latestUser.userId())
                .attribute(Principal.class.getName(), new LoginUserAuthenticationToken(latestUser))
                .attribute(ChaosJwtClaims.TENANT_ID, latestUser.tenantId() == null ? "" : latestUser.tenantId())
                .build();
    }

    private void auditSuccess(Authentication result, OAuth2Authorization previousAuthorization) {
        if (!(result instanceof OAuth2AccessTokenAuthenticationToken tokenAuthentication)) {
            return;
        }
        RegisteredClient registeredClient = tokenAuthentication.getRegisteredClient();
        OAuth2Authorization authorization = authorizationService.findByToken(
                tokenAuthentication.getAccessToken().getTokenValue(),
                OAuth2TokenType.ACCESS_TOKEN
        );
        boolean wasRotated = rotated(previousAuthorization, authorization);
        String tenantId = authorization == null
                ? AuthorizationSession.resolveTenantId(previousAuthorization)
                : AuthorizationSession.resolveTenantId(authorization);
        if (wasRotated && previousAuthorization != null && previousAuthorization.getRefreshToken() != null) {
            recordRotatedTombstone(
                    previousAuthorization.getRefreshToken().getToken().getTokenValue(),
                    previousAuthorization.getRefreshToken().getToken().getExpiresAt(),
                    authorization.getId(),
                    tenantId,
                    authorization.getPrincipalName(),
                    registeredClient.getClientId()
            );
        }
        AuthorizationLoginContext loginContext = loginContext(authorization, previousAuthorization);
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_REFRESH_SUCCESS, AuditOutcome.SUCCESS)
                .principalId(authorization == null ? "" : authorization.getPrincipalName())
                .tenantId(tenantId)
                .clientId(registeredClient.getClientId())
                .ip(loginContext.ip())
                .attributes(auditAttributes(loginContext, wasRotated))
                .build());
    }

    private void refreshSessionIndex(Authentication result) {
        if (!(result instanceof OAuth2AccessTokenAuthenticationToken tokenAuthentication) || sessionRegistry == null) {
            return;
        }
        OAuth2Authorization authorization = authorizationService.findByToken(
                tokenAuthentication.getAccessToken().getTokenValue(),
                OAuth2TokenType.ACCESS_TOKEN
        );
        if (authorization != null && !sessionRegistry.isNoop()) {
            sessionRegistry.save(authorization);
        }
    }

    private void auditReplayIfNecessary(
            OAuth2RefreshTokenAuthenticationToken refreshAuthentication,
            OAuth2Authorization previousAuthorization,
            OAuth2AuthenticationException ex) {
        if (!properties.getRefreshToken().isSecurityEnabled() || previousAuthorization != null) {
            return;
        }
        OAuth2ClientAuthenticationToken clientAuthentication = clientAuthentication(refreshAuthentication);
        String clientId = clientAuthentication == null || clientAuthentication.getRegisteredClient() == null
                ? ""
                : clientAuthentication.getRegisteredClient().getClientId();
        RefreshTokenTombstone tombstone = tombstoneStore.consume(hashToken(refreshAuthentication.getRefreshToken()));
        boolean familyRevoked = false;
        String principalId = "";
        String tenantId = "";
        if (tombstone != null) {
            principalId = tombstone.principalName();
            tenantId = tombstone.tenantId();
            OAuth2Authorization activeFamily = authorizationService.findById(tombstone.authorizationId());
            if (activeFamily != null) {
                if (tenantId.isEmpty()) {
                    tenantId = AuthorizationSession.resolveTenantId(activeFamily);
                }
                tokenRevoker.revokeAccessToken(activeFamily);
                authorizationService.remove(activeFamily);
                if (sessionRegistry != null) {
                    sessionRegistry.remove(activeFamily);
                }
                familyRevoked = true;
            }
        }
        if (!properties.getRefreshToken().isAuditReplayEnabled()) {
            return;
        }
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_REFRESH_REPLAY, AuditOutcome.DENIED)
                .principalId(principalId)
                .tenantId(tenantId)
                .clientId(clientId)
                .reason(ex.getError().getErrorCode())
                .attributes(AuditAttributes.create()
                        .put("refreshTokenStatus", tombstone != null ? "rotated_replayed" : "not_found")
                        .put("familyRevoked", familyRevoked)
                        .build())
                .build());
    }

    private void recordRotatedTombstone(
            String rawRefreshToken,
            Instant expiresAt,
            String authorizationId,
            String tenantId,
            String principal,
            String clientId) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank() || authorizationId == null) {
            return;
        }
        Duration ttl = properties.getRefreshTokenTtl();
        if (expiresAt != null) {
            Duration remaining = Duration.between(Instant.now(), expiresAt);
            if (!remaining.isNegative() && !remaining.isZero()) {
                ttl = remaining;
            }
        }
        tombstoneStore.put(
                hashToken(rawRefreshToken),
                new RefreshTokenTombstone(
                        authorizationId,
                        tenantId == null ? "" : tenantId,
                        principal == null ? "" : principal,
                        clientId == null ? "" : clientId
                ),
                ttl
        );
    }

    static String hashToken(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private OAuth2ClientAuthenticationToken clientAuthentication(OAuth2RefreshTokenAuthenticationToken authentication) {
        Object principal = authentication.getPrincipal();
        return principal instanceof OAuth2ClientAuthenticationToken clientAuthentication ? clientAuthentication : null;
    }

    private AuthorizationLoginContext loginContext(
            OAuth2Authorization authorization,
            OAuth2Authorization previousAuthorization) {
        if (authorization != null) {
            AuthorizationLoginContext context =
                    AuthorizationLoginContext.fromAttributes(authorization.getAttributes());
            if (hasAnyValue(context)) {
                return context;
            }
        }
        return previousAuthorization == null
                ? AuthorizationLoginContext.empty()
                : AuthorizationLoginContext.fromAttributes(previousAuthorization.getAttributes());
    }

    private boolean rotated(OAuth2Authorization previousAuthorization, OAuth2Authorization authorization) {
        if (previousAuthorization == null || authorization == null
                || previousAuthorization.getRefreshToken() == null || authorization.getRefreshToken() == null) {
            return false;
        }
        String previous = previousAuthorization.getRefreshToken().getToken().getTokenValue();
        String current = authorization.getRefreshToken().getToken().getTokenValue();
        return !previous.equals(current);
    }

    private boolean hasAnyValue(AuthorizationLoginContext context) {
        return context != null && (!context.grantType().isBlank()
                || !context.deviceId().isBlank()
                || !context.ip().isBlank()
                || !context.userAgent().isBlank());
    }

    private Map<String, String> auditAttributes(AuthorizationLoginContext loginContext, boolean rotated) {
        return AuditAttributes.create()
                .putIfNotBlank("grantType", OAuth2ParameterNames.REFRESH_TOKEN)
                .putIfNotBlank("deviceId", loginContext.deviceId())
                .putIfNotBlank("userAgent", loginContext.userAgent())
                .put("rotated", rotated)
                .build();
    }

    private static final class OverridableAuthorizationService implements OAuth2AuthorizationService {

        private final OAuth2AuthorizationService delegate;

        private final ThreadLocal<OAuth2Authorization> overrideHolder;

        private OverridableAuthorizationService(
                OAuth2AuthorizationService delegate,
                ThreadLocal<OAuth2Authorization> overrideHolder) {
            this.delegate = delegate;
            this.overrideHolder = overrideHolder;
        }

        @Override
        public void save(OAuth2Authorization authorization) {
            delegate.save(authorization);
        }

        @Override
        public void remove(OAuth2Authorization authorization) {
            delegate.remove(authorization);
        }

        @Override
        public OAuth2Authorization findById(String id) {
            return delegate.findById(id);
        }

        @Override
        public OAuth2Authorization findByToken(String token, OAuth2TokenType tokenType) {
            if (OAuth2TokenType.REFRESH_TOKEN.equals(tokenType)) {
                OAuth2Authorization override = overrideHolder.get();
                if (override != null
                        && override.getRefreshToken() != null
                        && token != null
                        && token.equals(override.getRefreshToken().getToken().getTokenValue())) {
                    return override;
                }
            }
            return delegate.findByToken(token, tokenType);
        }
    }
}
