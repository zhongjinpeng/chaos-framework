package com.chaos.authorization.grant;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.authorization.mfa.MfaLoginGate;
import com.chaos.authorization.mfa.MfaRequiredException;
import com.chaos.authorization.kickout.AuthorizationKickoutService;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.ratelimit.AuthorizationRateLimiter;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import com.chaos.authorization.session.AuthorizationSessionParameterNames;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import java.security.Principal;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.util.StringUtils;

/**
 * 自定义 grant_type 认证提供者。
 *
 * <p>该提供者负责调用业务登录处理器、生成 access token/refresh token、保存 {@link OAuth2Authorization}，
 * 并在新授权保存成功后执行互踢策略。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosGrantAuthenticationProvider implements AuthenticationProvider {

    private final Map<String, ChaosGrantAuthenticationHandler> handlers;

    private final OAuth2AuthorizationService authorizationService;

    private final OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator;

    private final AuthorizationKickoutService kickoutService;

    private final AuthorizationSessionRegistry sessionRegistry;

    private final AuditEventPublisher auditEventPublisher;

    private final AuthorizationRateLimiter rateLimiter;

    private final MfaLoginGate mfaLoginGate;

    private volatile Set<String> userIpTrustedClients = Set.of();

    /**
     * 创建自定义 grant_type 认证提供者。
     */
    public ChaosGrantAuthenticationProvider(
            List<ChaosGrantAuthenticationHandler> handlers,
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            AuthorizationKickoutService kickoutService,
            AuditEventPublisher auditEventPublisher) {
        this(handlers, authorizationService, tokenGenerator, kickoutService, null, auditEventPublisher);
    }

    /**
     * 创建包含独立活跃会话注册表的自定义 grant_type 认证提供者。
     *
     * <p>无论 {@code kickout.enabled} 是否开启，只要存在非 Noop 会话注册表即维护活跃会话索引，
     * 支撑按用户或按租户强制下线；互踢动作仍仅由 {@link AuthorizationKickoutService} 按开关控制。</p>
     */
    public ChaosGrantAuthenticationProvider(
            List<ChaosGrantAuthenticationHandler> handlers,
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            AuthorizationKickoutService kickoutService,
            AuthorizationSessionRegistry sessionRegistry,
            AuditEventPublisher auditEventPublisher) {
        this(handlers, authorizationService, tokenGenerator, kickoutService, sessionRegistry, auditEventPublisher, null);
    }

    /**
     * 创建带认证端点配额的自定义 grant_type 认证提供者。
     *
     * <p>配额在客户端认证通过、调用业务登录处理器之前检查（按可信代理解析的客户端 IP 与全局维度），
     * 超限时抛出错误码为 {@link AuthorizationRateLimiter#RATE_LIMITED_ERROR} 的 OAuth2 异常，token 端点返回 429。</p>
     *
     * @param rateLimiter 认证端点配额守卫，可为 {@code null}（不限流）
     */
    public ChaosGrantAuthenticationProvider(
            List<ChaosGrantAuthenticationHandler> handlers,
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            AuthorizationKickoutService kickoutService,
            AuthorizationSessionRegistry sessionRegistry,
            AuditEventPublisher auditEventPublisher,
            AuthorizationRateLimiter rateLimiter) {
        this(handlers, authorizationService, tokenGenerator, kickoutService, sessionRegistry, auditEventPublisher,
                rateLimiter, null);
    }

    /**
     * 创建带两步验证的自定义 grant_type 认证提供者。
     *
     * @param mfaLoginGate 两步验证，可为 {@code null}（不启用）
     * @since 4.4.0
     */
    public ChaosGrantAuthenticationProvider(
            List<ChaosGrantAuthenticationHandler> handlers,
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            AuthorizationKickoutService kickoutService,
            AuthorizationSessionRegistry sessionRegistry,
            AuditEventPublisher auditEventPublisher,
            AuthorizationRateLimiter rateLimiter,
            MfaLoginGate mfaLoginGate) {
        this.mfaLoginGate = mfaLoginGate;
        this.rateLimiter = rateLimiter;
        this.handlers = new LinkedHashMap<>();
        handlers.forEach(handler -> this.handlers.put(handler.grantType().getValue(), handler));
        this.authorizationService = authorizationService;
        this.tokenGenerator = tokenGenerator;
        this.kickoutService = kickoutService;
        this.sessionRegistry = sessionRegistry;
        this.auditEventPublisher = auditEventPublisher;
    }

    /**
     * 设置可以用 {@code user_ip} 参数代终端用户上报 IP 的客户端。
     *
     * <p>名单内的客户端通过认证后，请求里格式合法的 {@code user_ip} 会替换服务端解析出的 IP，
     * 用于按 IP 的登录配额、登录上下文、审计以及传给登录处理器的 {@code ip} 参数。名单外的客户端传入时忽略。</p>
     *
     * @param clientIds 客户端 ID，可为 {@code null}（不接受 {@code user_ip}）
     * @since 4.4.0
     */
    public void setUserIpTrustedClients(Collection<String> clientIds) {
        this.userIpTrustedClients = TrustedUserIps.normalize(clientIds);
    }

    /**
     * 完成自定义 grant_type 登录认证和 token 签发。
     */
    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        ChaosGrantAuthenticationToken grantAuthentication = (ChaosGrantAuthenticationToken) authentication;
        OAuth2ClientAuthenticationToken clientPrincipal = authenticatedClient(grantAuthentication);
        RegisteredClient registeredClient = clientPrincipal.getRegisteredClient();
        // 第二步只能延续同一客户端已获准的第一步登录，不需要单独授权
        boolean secondFactor = ChaosAuthorizationGrantTypes.MFA.equals(grantAuthentication.getGrantType());
        if (!secondFactor
                && !registeredClient.getAuthorizationGrantTypes().contains(grantAuthentication.getGrantType())) {
            throw oauth2(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT,
                    "client is not authorized for grant_type: " + grantAuthentication.getGrantType().getValue());
        }

        ChaosGrantAuthenticationHandler handler = handlers.get(grantAuthentication.getGrantType().getValue());
        if (handler == null) {
            throw oauth2(OAuth2ErrorCodes.UNSUPPORTED_GRANT_TYPE,
                    "unsupported grant_type: " + grantAuthentication.getGrantType().getValue());
        }

        Map<String, Object> loginParameters = TrustedUserIps.apply(
                grantAuthentication.getAdditionalParameters(), registeredClient.getClientId(), userIpTrustedClients);
        AuthorizationLoginContext loginContext = loginContext(grantAuthentication, loginParameters);
        LoginUser loginUser;
        try {
            enforceRateLimit(grantAuthentication, loginContext);
            loginUser = handler.authenticate(loginParameters, registeredClient.getClientId());
            if (mfaLoginGate != null && !secondFactor) {
                mfaLoginGate.check(loginUser, grantAuthentication.getGrantType().getValue(),
                        registeredClient.getClientId());
            }
        } catch (MfaRequiredException ex) {
            publishMfaRequired(registeredClient, ex.challenge().user(), loginContext);
            throw ex;
        } catch (AuthenticationException ex) {
            publishLoginFailure(registeredClient, loginParameters, loginContext, ex);
            throw ex;
        }
        LoginUserAuthenticationToken userPrincipal = new LoginUserAuthenticationToken(loginUser);
        Set<String> authorizedScopes = resolveAuthorizedScopes(registeredClient, grantAuthentication.getAdditionalParameters());

        OAuth2Authorization.Builder authorizationBuilder = OAuth2Authorization.withRegisteredClient(registeredClient)
                .principalName(loginUser.userId())
                .authorizationGrantType(grantAuthentication.getGrantType())
                .authorizedScopes(authorizedScopes)
                .attribute(Principal.class.getName(), userPrincipal)
                .attribute(ChaosJwtClaims.TENANT_ID, loginUser.tenantId() == null ? "" : loginUser.tenantId())
                .attribute(AuthorizationSessionAttributes.LOGIN_CONTEXT, loginContext)
                .attribute(AuthorizationSessionAttributes.SESSION_STARTED_AT, System.currentTimeMillis());
        String parentAuthorizationId = handler.parentAuthorizationId(loginParameters);
        if (parentAuthorizationId != null) {
            authorizationBuilder.attribute(
                    AuthorizationSessionAttributes.PARENT_AUTHORIZATION_ID, parentAuthorizationId);
        }

        OAuth2AccessToken accessToken = generateAccessToken(
                registeredClient, userPrincipal, grantAuthentication, authorizedScopes, authorizationBuilder);
        OAuth2RefreshToken refreshToken = generateRefreshToken(
                registeredClient, userPrincipal, grantAuthentication, authorizedScopes, authorizationBuilder);

        OAuth2Authorization authorization = authorizationBuilder.build();
        authorizationService.save(authorization);
        if (handler.createsSession()) {
            kickoutAfterSave(loginUser, registeredClient, loginContext, authorization);
        }
        if (sessionRegistry != null && !sessionRegistry.isNoop()) {
            sessionRegistry.save(authorization);
        }
        kickoutService.record(loginUser, registeredClient, authorization, loginContext);
        if (parentAuthorizationId != null && authorizationService.findById(parentAuthorizationId) == null) {
            // 换取期间来源会话已经退出：退出时还看不到这个授权，由这里撤回。令牌没有返回给客户端，不需要拉黑
            authorizationService.remove(authorization);
            if (sessionRegistry != null && !sessionRegistry.isNoop()) {
                sessionRegistry.remove(authorization);
            }
            throw oauth2(OAuth2ErrorCodes.INVALID_GRANT, "the source session has ended");
        }
        publishLoginSuccess(registeredClient, loginUser, loginContext);
        return new OAuth2AccessTokenAuthenticationToken(
                registeredClient, clientPrincipal, accessToken, refreshToken, additionalParameters(loginUser));
    }

    /**
     * 检查登录配额：超限时不调用业务身份服务，直接返回 429。
     */
    private void enforceRateLimit(
            ChaosGrantAuthenticationToken grantAuthentication,
            AuthorizationLoginContext loginContext) {
        if (rateLimiter != null
                && !rateLimiter.tryAcquireLogin(grantAuthentication.getGrantType().getValue(), loginContext.ip())) {
            throw oauth2(AuthorizationRateLimiter.RATE_LIMITED_ERROR, "too many login requests, please try again later");
        }
    }

    /**
     * 新授权保存成功后再执行互踢，并保留刚签发的授权。
     *
     * <p>互踢放在签发之后：token 生成或授权保存失败时用户原有会话不受影响，不会出现旧会话已被踢、
     * 新会话又没签出来的情况。互踢本身失败时撤回刚保存的新授权并抛出异常，保证开启互踢后不会残留并存会话。</p>
     */
    private void kickoutAfterSave(
            LoginUser loginUser,
            RegisteredClient registeredClient,
            AuthorizationLoginContext loginContext,
            OAuth2Authorization authorization) {
        try {
            kickoutService.kickout(loginUser, registeredClient, loginContext, authorization.getId());
        } catch (RuntimeException ex) {
            try {
                authorizationService.remove(authorization);
            } catch (RuntimeException removeFailure) {
                ex.addSuppressed(removeFailure);
            }
            throw ex;
        }
    }

    /**
     * 发布登录失败审计。
     *
     * <p>失败事件的租户取自请求参数而不是登录用户：这时候还没认证成功，没有用户对象。</p>
     */
    private void publishLoginFailure(
            RegisteredClient registeredClient,
            Map<String, Object> loginParameters,
            AuthorizationLoginContext loginContext,
            AuthenticationException ex) {
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_LOGIN_FAILURE, AuditOutcome.FAILURE)
                .tenantId(LoginAuditAttributes.tenant(loginParameters))
                .clientId(registeredClient.getClientId())
                .ip(loginContext.ip())
                .reason(loginFailureReason(ex))
                .attributes(LoginAuditAttributes.from(loginParameters, loginContext))
                .build());
    }

    /**
     * 对外 OAuth2 异常会隐藏账号校验细节，审计日志保留业务身份服务给出的原始失败原因。
     */
    static String loginFailureReason(AuthenticationException exception) {
        if (exception instanceof OAuth2AuthenticationException
                && exception.getCause() instanceof AuthenticationException cause
                && StringUtils.hasText(cause.getMessage())) {
            return cause.getMessage();
        }
        return exception.getMessage();
    }

    /**
     * 第一步通过、等待第二步验证：单独记录，密码已泄露时可以从这里发现。
     */
    private void publishMfaRequired(
            RegisteredClient registeredClient,
            LoginUser loginUser,
            AuthorizationLoginContext loginContext) {
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_LOGIN_MFA_REQUIRED, AuditOutcome.SUCCESS)
                .principalId(loginUser.userId())
                .tenantId(loginUser.tenantId())
                .clientId(registeredClient.getClientId())
                .ip(loginContext.ip())
                .attributes(LoginAuditAttributes.from(loginUser.username(), loginContext))
                .build());
    }

    /**
     * 发布登录成功审计。
     */
    private void publishLoginSuccess(
            RegisteredClient registeredClient,
            LoginUser loginUser,
            AuthorizationLoginContext loginContext) {
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_LOGIN_SUCCESS, AuditOutcome.SUCCESS)
                .principalId(loginUser.userId())
                .tenantId(loginUser.tenantId())
                .clientId(registeredClient.getClientId())
                .ip(loginContext.ip())
                .attributes(LoginAuditAttributes.from(loginUser.username(), loginContext))
                .build());
    }

    /**
     * 令牌响应里附带的用户信息。
     *
     * <p>键名复用 {@link ChaosJwtClaims}：资源服务器、网关按同一组常量解析，写死字符串迟早两边对不上。</p>
     */
    private Map<String, Object> additionalParameters(LoginUser loginUser) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put(ChaosJwtClaims.USER_ID, nullToEmpty(loginUser.userId()));
        parameters.put(ChaosJwtClaims.USERNAME, nullToEmpty(loginUser.username()));
        // 租户为空表示平台用户，与授权对象属性、会话索引一致按空串处理
        parameters.put(ChaosJwtClaims.TENANT_ID, nullToEmpty(loginUser.tenantId()));
        return parameters;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /**
     * 判断是否支持当前认证请求类型。
     */
    @Override
    public boolean supports(Class<?> authentication) {
        return ChaosGrantAuthenticationToken.class.isAssignableFrom(authentication);
    }

    /**
     * 生成 access token 并写入授权对象。
     */
    private OAuth2AccessToken generateAccessToken(
            RegisteredClient registeredClient,
            Authentication principal,
            ChaosGrantAuthenticationToken grantAuthentication,
            Set<String> authorizedScopes,
            OAuth2Authorization.Builder authorizationBuilder) {
        OAuth2TokenContext tokenContext = tokenContext(
                registeredClient, principal, grantAuthentication, OAuth2TokenType.ACCESS_TOKEN, authorizedScopes);
        OAuth2Token generatedToken = tokenGenerator.generate(tokenContext);
        if (generatedToken == null) {
            throw oauth2(OAuth2ErrorCodes.SERVER_ERROR, "access token generation failed");
        }
        OAuth2AccessToken accessToken = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                generatedToken.getTokenValue(),
                generatedToken.getIssuedAt(),
                generatedToken.getExpiresAt(),
                authorizedScopes
        );
        if (generatedToken instanceof ClaimAccessor claimAccessor) {
            authorizationBuilder.token(accessToken, metadata ->
                    metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claimAccessor.getClaims()));
        } else {
            authorizationBuilder.accessToken(accessToken);
        }
        return accessToken;
    }

    /**
     * 在客户端支持 refresh_token 时生成 refresh token。
     */
    private OAuth2RefreshToken generateRefreshToken(
            RegisteredClient registeredClient,
            Authentication principal,
            ChaosGrantAuthenticationToken grantAuthentication,
            Set<String> authorizedScopes,
            OAuth2Authorization.Builder authorizationBuilder) {
        if (!registeredClient.getAuthorizationGrantTypes()
                .contains(org.springframework.security.oauth2.core.AuthorizationGrantType.REFRESH_TOKEN)) {
            return null;
        }
        OAuth2TokenContext tokenContext = tokenContext(
                registeredClient, principal, grantAuthentication, OAuth2TokenType.REFRESH_TOKEN, authorizedScopes);
        OAuth2Token generatedToken = tokenGenerator.generate(tokenContext);
        if (generatedToken == null) {
            return null;
        }
        if (!(generatedToken instanceof OAuth2RefreshToken refreshToken)) {
            throw oauth2(OAuth2ErrorCodes.SERVER_ERROR, "refresh token generation failed");
        }
        authorizationBuilder.refreshToken(refreshToken);
        return refreshToken;
    }

    /**
     * 构建 Spring Authorization Server token 生成上下文。
     */
    private OAuth2TokenContext tokenContext(
            RegisteredClient registeredClient,
            Authentication principal,
            ChaosGrantAuthenticationToken grantAuthentication,
            OAuth2TokenType tokenType,
            Set<String> authorizedScopes) {
        return DefaultOAuth2TokenContext.builder()
                .registeredClient(registeredClient)
                .principal(principal)
                .authorizationServerContext(AuthorizationServerContextHolder.getContext())
                .authorizedScopes(authorizedScopes)
                .tokenType(tokenType)
                .authorizationGrantType(grantAuthentication.getGrantType())
                .authorizationGrant(grantAuthentication)
                .build();
    }

    /**
     * 解析并校验请求授权范围。
     */
    private Set<String> resolveAuthorizedScopes(RegisteredClient registeredClient, Map<String, Object> parameters) {
        Object requestedScope = parameters.get(OAuth2ParameterNames.SCOPE);
        if (!(requestedScope instanceof String scope) || !StringUtils.hasText(scope)) {
            return registeredClient.getScopes();
        }
        Set<String> requestedScopes = Arrays.stream(scope.split(" "))
                .filter(StringUtils::hasText)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!registeredClient.getScopes().containsAll(requestedScopes)) {
            throw oauth2(OAuth2ErrorCodes.INVALID_SCOPE, "requested scope is not allowed");
        }
        return requestedScopes;
    }

    /**
     * 解析已认证的 OAuth2 客户端。
     */
    private OAuth2ClientAuthenticationToken authenticatedClient(Authentication authentication) {
        if (authentication.getPrincipal() instanceof OAuth2ClientAuthenticationToken clientPrincipal
                && clientPrincipal.isAuthenticated()) {
            return clientPrincipal;
        }
        throw oauth2(OAuth2ErrorCodes.INVALID_CLIENT, "client authentication is required");
    }

    /**
     * 创建 OAuth2 认证异常。
     */
    private OAuth2AuthenticationException oauth2(String code, String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(code, description, null));
    }

    /**
     * 构建登录上下文。
     */
    private AuthorizationLoginContext loginContext(
            ChaosGrantAuthenticationToken grantAuthentication,
            Map<String, Object> parameters) {
        return new AuthorizationLoginContext(
                grantAuthentication.getGrantType().getValue(),
                stringValue(parameters.get(AuthorizationSessionParameterNames.DEVICE_ID)),
                stringValue(parameters.get("ip")),
                stringValue(parameters.get("user_agent"))
        );
    }

    private String stringValue(Object value) {
        return value instanceof String text ? text : "";
    }
}
