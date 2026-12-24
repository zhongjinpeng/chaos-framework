package com.chaos.authorization.token;

import com.chaos.authorization.grant.LoginUserAuthenticationToken;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import java.security.Principal;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenClaimsContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

/**
 * JWT claim 定制器。
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosTokenCustomizer implements OAuth2TokenCustomizer<JwtEncodingContext> {

    private static final OAuth2TokenType ID_TOKEN = new OAuth2TokenType(OidcParameterNames.ID_TOKEN);

    /**
     * {@code id_token} 的会话标识 claim，后端通道登出的 {@code logout_token} 用同一个值。
     */
    private static final String SID = "sid";

    /**
     * 将 token 标识、客户端、grant_type、用户、租户、角色和权限写入 JWT claim。
     */
    @Override
    public void customize(JwtEncodingContext context) {
        if (ID_TOKEN.equals(context.getTokenType())) {
            customizeIdToken(context);
            return;
        }
        if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
            return;
        }
        context.getClaims()
                .id(UUID.randomUUID().toString())
                .claim(ChaosJwtClaims.CLIENT_ID, context.getRegisteredClient().getClientId())
                .claim(ChaosJwtClaims.GRANT_TYPE, context.getAuthorizationGrantType().getValue());
        AuthorizationLoginContext loginContext = loginContext(context);
        if (loginContext.hasDeviceId()) {
            context.getClaims().claim(ChaosJwtClaims.DEVICE_ID, loginContext.deviceId());
        }

        LoginUser user = resolveLoginUser(context);
        if (user != null) {
            writeUserClaims(context, user);
            return;
        }
        copyUserClaimsFromAuthorization(context);
    }

    /**
     * 给 {@code id_token} 写入 {@code sid} 与 {@code auth_time}。
     *
     * <p>两个值来自授权端点写在授权对象上的统一登录会话信息，带 {@code sid} 时同时写入 {@code tenantId}；不是经统一登录会话签发的授权没有这两个属性，
     * {@code id_token} 保持 Spring Authorization Server 的默认内容。刷新令牌重新签发 {@code id_token} 时属性仍在，
     * 前后两次的 {@code sid} 相同。</p>
     */
    private void customizeIdToken(JwtEncodingContext context) {
        OAuth2Authorization authorization = context.getAuthorization();
        AuthorizationSessionAttributes.ssoSessionId(authorization)
                .ifPresent(sessionId -> context.getClaims().claim(SID, sessionId));
        AuthorizationSessionAttributes.authTime(authorization)
                .ifPresent(authTime -> context.getClaims().claim(IdTokenClaimNames.AUTH_TIME, authTime));
        if (AuthorizationSessionAttributes.ssoSessionId(authorization).isPresent()) {
            // 登出时要按租户查会话索引，租户随会话标识一起写入
            LoginUser user = resolveLoginUser(context);
            if (user != null) {
                context.getClaims().claim(ChaosJwtClaims.TENANT_ID, nullToEmpty(user.tenantId()));
            }
        }
    }

    /**
     * 定制 opaque/reference access token claim，供 introspection 返回给资源服务器和网关。
     */
    public void customizeOpaque(OAuth2TokenClaimsContext context) {
        if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
            return;
        }
        context.getClaims()
                .id(UUID.randomUUID().toString())
                .claim(ChaosJwtClaims.CLIENT_ID, context.getRegisteredClient().getClientId())
                .claim(ChaosJwtClaims.GRANT_TYPE, context.getAuthorizationGrantType().getValue());
        AuthorizationLoginContext loginContext = loginContext(context);
        if (loginContext.hasDeviceId()) {
            context.getClaims().claim(ChaosJwtClaims.DEVICE_ID, loginContext.deviceId());
        }

        LoginUser user = resolveLoginUser(context);
        if (user != null) {
            writeUserClaims(context, user);
        }
    }

    private LoginUser resolveLoginUser(JwtEncodingContext context) {
        if (context.getPrincipal() instanceof LoginUserAuthenticationToken authentication) {
            return authentication.getPrincipal();
        }
        OAuth2Authorization authorization = context.getAuthorization();
        if (authorization == null) {
            return null;
        }
        Object principal = authorization.getAttribute(Principal.class.getName());
        if (principal instanceof LoginUserAuthenticationToken authentication) {
            return authentication.getPrincipal();
        }
        return null;
    }

    private LoginUser resolveLoginUser(OAuth2TokenClaimsContext context) {
        if (context.getPrincipal() instanceof LoginUserAuthenticationToken authentication) {
            return authentication.getPrincipal();
        }
        OAuth2Authorization authorization = context.getAuthorization();
        if (authorization == null) {
            return null;
        }
        Object principal = authorization.getAttribute(Principal.class.getName());
        if (principal instanceof LoginUserAuthenticationToken authentication) {
            return authentication.getPrincipal();
        }
        return null;
    }

    private AuthorizationLoginContext loginContext(JwtEncodingContext context) {
        OAuth2Authorization authorization = context.getAuthorization();
        if (authorization == null) {
            return AuthorizationLoginContext.empty();
        }
        return AuthorizationLoginContext.fromAttributes(authorization.getAttributes());
    }

    private AuthorizationLoginContext loginContext(OAuth2TokenClaimsContext context) {
        OAuth2Authorization authorization = context.getAuthorization();
        if (authorization == null) {
            return AuthorizationLoginContext.empty();
        }
        return AuthorizationLoginContext.fromAttributes(authorization.getAttributes());
    }

    private void writeUserClaims(JwtEncodingContext context, LoginUser user) {
        context.getClaims()
                .subject(user.userId())
                .claim(ChaosJwtClaims.USER_ID, user.userId())
                .claim(ChaosJwtClaims.USERNAME, nullToEmpty(user.username()))
                .claim(ChaosJwtClaims.PREFERRED_USERNAME, nullToEmpty(user.username()))
                .claim(ChaosJwtClaims.TENANT_ID, nullToEmpty(user.tenantId()))
                .claim(ChaosJwtClaims.ROLES, user.roles())
                .claim(ChaosJwtClaims.PERMISSIONS, user.permissions());
    }

    private void writeUserClaims(OAuth2TokenClaimsContext context, LoginUser user) {
        context.getClaims()
                .subject(user.userId())
                .claim(ChaosJwtClaims.USER_ID, user.userId())
                .claim(ChaosJwtClaims.USERNAME, nullToEmpty(user.username()))
                .claim(ChaosJwtClaims.PREFERRED_USERNAME, nullToEmpty(user.username()))
                .claim(ChaosJwtClaims.TENANT_ID, nullToEmpty(user.tenantId()))
                .claim(ChaosJwtClaims.ROLES, user.roles())
                .claim(ChaosJwtClaims.PERMISSIONS, user.permissions());
    }

    /**
     * 租户为空表示平台用户：claim 写空串，与授权对象属性、会话索引的处理保持一致（claim 不允许写 null）。
     */
    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private void copyUserClaimsFromAuthorization(JwtEncodingContext context) {
        OAuth2Authorization authorization = context.getAuthorization();
        if (authorization == null || authorization.getAccessToken() == null) {
            return;
        }
        Map<String, Object> claims = authorization.getAccessToken().getClaims();
        copyClaim(context, claims, JwtClaimNames.SUB);
        copyClaim(context, claims, ChaosJwtClaims.USER_ID);
        copyClaim(context, claims, ChaosJwtClaims.USERNAME);
        copyClaim(context, claims, ChaosJwtClaims.PREFERRED_USERNAME);
        copyClaim(context, claims, ChaosJwtClaims.TENANT_ID);
        copyClaim(context, claims, ChaosJwtClaims.ROLES);
        copyClaim(context, claims, ChaosJwtClaims.PERMISSIONS);
    }

    private void copyClaim(JwtEncodingContext context, Map<String, Object> claims, String claimName) {
        Object value = claims.get(claimName);
        if (value != null) {
            context.getClaims().claim(claimName, value);
        }
    }
}
