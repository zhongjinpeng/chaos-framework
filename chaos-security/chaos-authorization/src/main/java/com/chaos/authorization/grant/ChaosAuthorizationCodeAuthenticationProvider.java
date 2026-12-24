package com.chaos.authorization.grant;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.authorization.kickout.AuthorizationKickoutService;
import com.chaos.authorization.kickout.AuthorizationSession;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import com.chaos.authorization.session.AuthorizationSessionParameterNames;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import java.security.Principal;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

/**
 * 授权码换令牌的认证提供者。
 *
 * <p>授权码校验、PKCE、令牌与 {@code id_token} 的签发仍由 Spring Authorization Server 完成。签发成功后本类补上
 * 自定义 grant_type 登录已有的三件事：给授权对象写入登录上下文与会话起始时间、登记到会话索引、写登录审计。
 * 不登记的话，“按用户撤销全部会话”撤不到授权码换出的令牌。</p>
 *
 * <p>登记失败时撤回刚签发的授权并让本次换令牌失败，不留下索引之外的令牌。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class ChaosAuthorizationCodeAuthenticationProvider implements AuthenticationProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosAuthorizationCodeAuthenticationProvider.class);

    private final OAuth2AuthorizationService authorizationService;

    private final AuthorizationKickoutService kickoutService;

    private final AuthorizationSessionRegistry sessionRegistry;

    private final AuditEventPublisher auditEventPublisher;

    private final OAuth2AuthorizationCodeAuthenticationProvider delegate;

    private volatile boolean kickoutEnabled;

    private volatile Set<String> userIpTrustedClients = Set.of();

    /**
     * 创建授权码换令牌的认证提供者。
     *
     * @param authorizationService 授权存储
     * @param tokenGenerator 令牌生成器
     * @param kickoutService 互踢服务
     * @param sessionRegistry 会话索引，可为 {@code null}
     * @param auditEventPublisher 审计事件发布器
     */
    public ChaosAuthorizationCodeAuthenticationProvider(
            OAuth2AuthorizationService authorizationService,
            OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
            AuthorizationKickoutService kickoutService,
            AuthorizationSessionRegistry sessionRegistry,
            AuditEventPublisher auditEventPublisher) {
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService must not be null");
        this.kickoutService = Objects.requireNonNull(kickoutService, "kickoutService must not be null");
        this.sessionRegistry = sessionRegistry;
        this.auditEventPublisher = Objects.requireNonNull(auditEventPublisher, "auditEventPublisher must not be null");
        this.delegate = new OAuth2AuthorizationCodeAuthenticationProvider(authorizationService, tokenGenerator);
    }

    /**
     * 设置换出令牌后是否按互踢范围踢掉该用户的旧会话，默认不踢。
     *
     * @param kickoutEnabled 是否参与互踢
     */
    public void setKickoutEnabled(boolean kickoutEnabled) {
        this.kickoutEnabled = kickoutEnabled;
    }

    /**
     * 设置可以用 {@code user_ip} 参数代终端用户上报 IP 的客户端。
     *
     * @param clientIds 客户端 ID，可为 {@code null}
     */
    public void setUserIpTrustedClients(Collection<String> clientIds) {
        this.userIpTrustedClients = TrustedUserIps.normalize(clientIds);
    }

    /**
     * 用授权码换令牌，成功后登记会话并写登录审计。
     */
    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        OAuth2AuthorizationCodeAuthenticationToken codeAuthentication =
                (OAuth2AuthorizationCodeAuthenticationToken) authentication;
        RegisteredClient requestClient = registeredClient(codeAuthentication);
        AuthorizationLoginContext loginContext = loginContext(codeAuthentication, requestClient);
        Authentication result;
        try {
            result = delegate.authenticate(authentication);
        } catch (AuthenticationException ex) {
            publishFailure(requestClient, loginContext, ex);
            throw ex;
        }
        if (!(result instanceof OAuth2AccessTokenAuthenticationToken tokenAuthentication)) {
            return result;
        }
        OAuth2Authorization issued = authorizationService.findByToken(
                tokenAuthentication.getAccessToken().getTokenValue(), OAuth2TokenType.ACCESS_TOKEN);
        if (issued == null) {
            // 令牌刚签发却查不到：存储不可用或不一致，宁可失败也不放出索引之外的令牌
            throw serverError("issued authorization could not be loaded");
        }
        RegisteredClient registeredClient = tokenAuthentication.getRegisteredClient();
        LoginUser loginUser = loginUser(issued);
        OAuth2Authorization authorization = withSessionAttributes(issued, loginContext, loginUser);
        try {
            authorizationService.save(authorization);
            if (kickoutEnabled && loginUser != null) {
                kickoutService.kickout(loginUser, registeredClient, loginContext, authorization.getId());
            }
            if (sessionRegistry != null && !sessionRegistry.isNoop()) {
                sessionRegistry.save(authorization);
            }
            if (loginUser != null) {
                kickoutService.record(loginUser, registeredClient, authorization, loginContext);
            }
        } catch (RuntimeException ex) {
            removeQuietly(authorization, ex);
            LOGGER.error("Failed to register the authorization issued by authorization_code, it has been removed", ex);
            throw serverError("session registration failed");
        }
        publishSuccess(registeredClient, authorization, loginUser, loginContext);
        return result;
    }

    /**
     * 判断是否支持当前认证请求类型。
     */
    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2AuthorizationCodeAuthenticationToken.class.isAssignableFrom(authentication);
    }

    /**
     * 写入登录上下文、租户与会话起始时间。会话起始时间取统一登录会话的认证时间，没有时取当前时间。
     */
    private static OAuth2Authorization withSessionAttributes(
            OAuth2Authorization issued,
            AuthorizationLoginContext loginContext,
            LoginUser loginUser) {
        OAuth2Authorization.Builder builder = OAuth2Authorization.from(issued)
                .attribute(AuthorizationSessionAttributes.LOGIN_CONTEXT, loginContext);
        if (issued.getAttribute(ChaosJwtClaims.TENANT_ID) == null) {
            String tenantId = loginUser == null || loginUser.tenantId() == null ? "" : loginUser.tenantId();
            builder.attribute(ChaosJwtClaims.TENANT_ID, tenantId);
        }
        if (AuthorizationSessionAttributes.sessionStartedAt(issued).isEmpty()) {
            long startedAt = AuthorizationSessionAttributes.authTime(issued)
                    .map(java.time.Instant::toEpochMilli)
                    .orElseGet(System::currentTimeMillis);
            builder.attribute(AuthorizationSessionAttributes.SESSION_STARTED_AT, startedAt);
        }
        return builder.build();
    }

    private void removeQuietly(OAuth2Authorization authorization, RuntimeException cause) {
        try {
            authorizationService.remove(authorization);
        } catch (RuntimeException removeFailure) {
            cause.addSuppressed(removeFailure);
        }
        try {
            if (sessionRegistry != null && !sessionRegistry.isNoop()) {
                sessionRegistry.remove(authorization);
            }
        } catch (RuntimeException removeFailure) {
            cause.addSuppressed(removeFailure);
        }
    }

    private void publishSuccess(
            RegisteredClient registeredClient,
            OAuth2Authorization authorization,
            LoginUser loginUser,
            AuthorizationLoginContext loginContext) {
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_LOGIN_SUCCESS, AuditOutcome.SUCCESS)
                .principalId(loginUser == null ? authorization.getPrincipalName() : loginUser.userId())
                .tenantId(AuthorizationSession.resolveTenantId(authorization))
                .clientId(registeredClient.getClientId())
                .ip(loginContext.ip())
                .attributes(LoginAuditAttributes.from(loginUser == null ? "" : loginUser.username(), loginContext))
                .build());
    }

    /**
     * 授权码无效、已使用、PKCE 校验不通过等：这时不知道是哪个用户，只记录客户端与来源。
     */
    private void publishFailure(
            RegisteredClient registeredClient,
            AuthorizationLoginContext loginContext,
            AuthenticationException ex) {
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_LOGIN_FAILURE, AuditOutcome.FAILURE)
                .clientId(registeredClient == null ? "" : registeredClient.getClientId())
                .ip(loginContext.ip())
                .reason(ChaosGrantAuthenticationProvider.loginFailureReason(ex))
                .attributes(LoginAuditAttributes.from("", loginContext))
                .build());
    }

    private static LoginUser loginUser(OAuth2Authorization authorization) {
        Object principal = authorization.getAttribute(Principal.class.getName());
        return principal instanceof LoginUserAuthenticationToken authentication ? authentication.getPrincipal() : null;
    }

    private static RegisteredClient registeredClient(OAuth2AuthorizationCodeAuthenticationToken authentication) {
        return authentication.getPrincipal() instanceof OAuth2ClientAuthenticationToken clientPrincipal
                ? clientPrincipal.getRegisteredClient()
                : null;
    }

    private AuthorizationLoginContext loginContext(
            OAuth2AuthorizationCodeAuthenticationToken authentication,
            RegisteredClient registeredClient) {
        Map<String, Object> parameters = TrustedUserIps.apply(
                authentication.getAdditionalParameters(),
                registeredClient == null ? null : registeredClient.getClientId(),
                userIpTrustedClients);
        return new AuthorizationLoginContext(
                AuthorizationGrantType.AUTHORIZATION_CODE.getValue(),
                stringValue(parameters.get(AuthorizationSessionParameterNames.DEVICE_ID)),
                stringValue(parameters.get(ChaosAuthorizationCodeAuthenticationConverter.IP)),
                stringValue(parameters.get(ChaosAuthorizationCodeAuthenticationConverter.USER_AGENT)));
    }

    private static String stringValue(Object value) {
        return value instanceof String text ? text : "";
    }

    private static OAuth2AuthenticationException serverError(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR, description, null));
    }
}
