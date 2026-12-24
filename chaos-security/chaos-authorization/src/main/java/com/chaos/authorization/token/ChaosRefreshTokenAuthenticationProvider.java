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

    /**
     * 轮换模式下单个 refresh token 刷新名额的占用时长：覆盖一次刷新的处理时间，之后旧 token 已被轮换、由墓碑兜底。
     */
    private static final Duration CLAIM_TTL = Duration.ofMinutes(1);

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
        boolean clientAuthorized = isClientAuthorizedFor(refreshAuthentication, previousAuthorization);
        String claimedHash = null;
        boolean rotating = rotatesRefreshToken(refreshAuthentication);
        if (clientAuthorized && rotating) {
            String tokenHash = hashToken(refreshAuthentication.getRefreshToken());
            if (!tryClaim(tokenHash)) {
                auditConcurrentRefresh(refreshAuthentication, previousAuthorization);
                throw new OAuth2AuthenticationException(new OAuth2Error(
                        OAuth2ErrorCodes.INVALID_GRANT, "refresh token is already being used", null));
            }
            claimedHash = tokenHash;
        }
        boolean succeeded = false;
        try {
            OAuth2Authorization effectivePrevious = clientAuthorized
                    ? refreshUserPrincipalIfAvailable(previousAuthorization)
                    : previousAuthorization;
            if (effectivePrevious != null && effectivePrevious != previousAuthorization) {
                refreshedAuthorizationOverride.set(effectivePrevious);
            }
            Authentication result = delegate.authenticate(authentication);
            succeeded = true;
            auditSuccess(result, effectivePrevious);
            refreshSessionIndex(result);
            if (rotating) {
                // 复用 refresh token 时多个客户端（多标签页）共享同一授权，撤销旧 token 会让它们互相踢掉对方。
                revokeReplacedAccessToken(previousAuthorization, result);
            }
            return result;
        } catch (OAuth2AuthenticationException ex) {
            auditReplayIfNecessary(refreshAuthentication, previousAuthorization, ex);
            throw ex;
        } finally {
            refreshedAuthorizationOverride.remove();
            if (claimedHash != null && !succeeded) {
                // 刷新失败（账号禁用、存储故障等）时释放占用，允许客户端立即重试；成功时旧 token 已轮换，占用自然过期。
                releaseClaimQuietly(claimedHash);
            }
        }
    }

    /**
     * 占用刷新名额；存储（如 Redis）故障按 OAuth2 {@code server_error} 返回，而不是让原始异常冒泡成 500。
     *
     * <p>实例在占用之后、释放之前崩溃时，该 refresh token 在 {@link #CLAIM_TTL}（1 分钟）内只能得到
     * {@code invalid_grant}，之后占用自动过期。</p>
     */
    private boolean tryClaim(String tokenHash) {
        try {
            return tombstoneStore.tryClaim(tokenHash, CLAIM_TTL);
        } catch (RuntimeException ex) {
            LOGGER.error("Refresh token claim store unavailable", ex);
            throw new OAuth2AuthenticationException(new OAuth2Error(
                    OAuth2ErrorCodes.SERVER_ERROR, "refresh token store is temporarily unavailable", null), ex);
        }
    }

    private void releaseClaimQuietly(String tokenHash) {
        try {
            tombstoneStore.releaseClaim(tokenHash);
        } catch (RuntimeException ex) {
            LOGGER.warn("Failed to release refresh token claim, retry is possible after it expires: {}", ex.toString());
        }
    }

    /**
     * 仅处理 refresh_token 请求。
     */
    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2RefreshTokenAuthenticationToken.class.isAssignableFrom(authentication);
    }

    /**
     * 当前客户端是否在每次刷新时轮换 refresh token（{@code reuse-refresh-tokens=false}）。
     */
    private boolean rotatesRefreshToken(OAuth2RefreshTokenAuthenticationToken refreshAuthentication) {
        OAuth2ClientAuthenticationToken clientAuth = clientAuthentication(refreshAuthentication);
        return clientAuth != null && clientAuth.getRegisteredClient() != null
                && !clientAuth.getRegisteredClient().getTokenSettings().isReuseRefreshTokens();
    }

    private void auditConcurrentRefresh(
            OAuth2RefreshTokenAuthenticationToken refreshAuthentication,
            OAuth2Authorization previousAuthorization) {
        if (!properties.getRefreshToken().isAuditReplayEnabled()) {
            return;
        }
        OAuth2ClientAuthenticationToken clientAuth = clientAuthentication(refreshAuthentication);
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_REFRESH_REPLAY, AuditOutcome.DENIED)
                .principalId(previousAuthorization.getPrincipalName())
                .tenantId(AuthorizationSession.resolveTenantId(previousAuthorization))
                .clientId(clientAuth == null || clientAuth.getRegisteredClient() == null
                        ? "" : clientAuth.getRegisteredClient().getClientId())
                .reason(OAuth2ErrorCodes.INVALID_GRANT)
                .attributes(AuditAttributes.create()
                        .put("refreshTokenStatus", "concurrent_use")
                        .put("familyRevoked", false)
                        .build())
                .build());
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
        Class<?> targetClass = AopUtils.getTargetClass(userService);
        return overrides(ReflectionUtils.findMethod(targetClass, "loadByUserId", String.class, String.class))
                || overrides(ReflectionUtils.findMethod(
                        targetClass, "loadByUserId", String.class, String.class, OAuth2Authorization.class));
    }

    private static boolean overrides(Method method) {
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
            reloaded = userService.loadByUserId(tenantId, userId, previousAuthorization);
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

    /**
     * 刷新后旧 access token 已从授权记录中被新 token 覆盖：注销、互踢和家族吊销只能定位到新 token，
     * 旧 token 在剩余有效期内仍能通过资源服务。这里把旧 token 写入撤销黑名单。
     *
     * <p>只在轮换模式（{@code reuse-refresh-tokens=false}）下调用：轮换模式有并发占用保护，每次刷新只有一个请求成功；
     * 复用模式下多个客户端共享 refresh token，撤销会让它们互相踢掉对方的 access token。</p>
     */
    private void revokeReplacedAccessToken(OAuth2Authorization previousAuthorization, Authentication result) {
        if (previousAuthorization == null || previousAuthorization.getAccessToken() == null
                || !(result instanceof OAuth2AccessTokenAuthenticationToken tokenAuthentication)) {
            return;
        }
        String previousValue = previousAuthorization.getAccessToken().getToken().getTokenValue();
        if (previousValue == null || previousValue.equals(tokenAuthentication.getAccessToken().getTokenValue())) {
            return;
        }
        try {
            tokenRevoker.revokeAccessToken(previousAuthorization);
        } catch (RuntimeException ex) {
            // 新 token 已签发成功，黑名单写入失败不应让本次刷新失败；旧 token 最迟在自身过期时失效。
            LOGGER.warn("Failed to revoke access token replaced by refresh_token grant: {}", ex.toString());
        }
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
