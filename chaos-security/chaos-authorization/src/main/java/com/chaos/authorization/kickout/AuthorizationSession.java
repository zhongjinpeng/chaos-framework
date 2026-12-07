package com.chaos.authorization.kickout;

import com.chaos.audit.AuditAttributes;
import com.chaos.authorization.grant.LoginUserAuthenticationToken;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.security.api.auth.ChaosJwtClaims;
import java.io.Serializable;
import java.security.Principal;
import java.time.Instant;
import java.util.Map;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

/**
 * 授权会话摘要。
 *
 * <p>该对象只保存互踢与会话下线所需的最小信息，避免会话索引直接依赖完整授权对象序列化结构。
 * JWT 模式下，即使当前授权服务器实例查不到旧授权对象，也可以使用 access token 标识写入撤销黑名单。</p>
 *
 * @param authorizationId 授权 ID
 * @param tenantId 租户 ID，未携带租户时为空字符串
 * @param principalName 用户主体标识
 * @param registeredClientId OAuth2 客户端 ID
 * @param accessTokenId access token 撤销标识
 * @param accessTokenExpiresAt access token 过期时间
 * @param grantType OAuth2 grant_type
 * @param deviceId 设备 ID
 * @param ip 客户端 IP
 * @param userAgent User-Agent
 * @author Michael
 * @since 1.0.0
 */
public record AuthorizationSession(
        String authorizationId,
        String tenantId,
        String principalName,
        String registeredClientId,
        String accessTokenId,
        Instant accessTokenExpiresAt,
        String grantType,
        String deviceId,
        String ip,
        String userAgent
) implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 规范化租户字段为空安全字符串。
     */
    public AuthorizationSession {
        tenantId = tenantId == null ? "" : tenantId.trim();
    }

    /**
     * 兼容不携带租户 ID 的旧版九参构造签名。
     *
     * @param authorizationId 授权 ID
     * @param principalName 用户主体标识
     * @param registeredClientId OAuth2 客户端 ID
     * @param accessTokenId access token 撤销标识
     * @param accessTokenExpiresAt access token 过期时间
     * @param grantType OAuth2 grant_type
     * @param deviceId 设备 ID
     * @param ip 客户端 IP
     * @param userAgent User-Agent
     */
    public AuthorizationSession(
            String authorizationId,
            String principalName,
            String registeredClientId,
            String accessTokenId,
            Instant accessTokenExpiresAt,
            String grantType,
            String deviceId,
            String ip,
            String userAgent) {
        this(
                authorizationId,
                "",
                principalName,
                registeredClientId,
                accessTokenId,
                accessTokenExpiresAt,
                grantType,
                deviceId,
                ip,
                userAgent
        );
    }

    /**
     * 转换为审计属性。
     *
     * <p>互踢事件无论由哪种会话索引实现发布，审计字段都必须一致，否则同一个动作在不同部署形态下
     * 落库的字段不同，审计查询就得写两套条件。</p>
     */
    public Map<String, String> auditAttributes() {
        return AuditAttributes.create()
                .putIfNotBlank("authorizationId", authorizationId)
                .putIfNotBlank("grantType", grantType)
                .putIfNotBlank("deviceId", deviceId)
                .putIfNotBlank("userAgent", userAgent)
                .build();
    }

    /**
     * 从完整授权对象提取会话摘要（含多租户标识）。
     *
     * @param authorization OAuth2 授权记录
     * @return 会话摘要
     */
    public static AuthorizationSession from(OAuth2Authorization authorization) {
        if (authorization == null) {
            throw new IllegalArgumentException("authorization must not be null");
        }
        OAuth2Authorization.Token<OAuth2AccessToken> accessToken = authorization.getAccessToken();
        String accessTokenId = accessToken == null ? null : AuthorizationTokenRevoker.resolveTokenId(accessToken);
        Instant accessTokenExpiresAt = accessToken == null ? null : accessToken.getToken().getExpiresAt();
        AuthorizationLoginContext loginContext = AuthorizationLoginContext.fromAttributes(authorization.getAttributes());
        String tenantId = resolveTenantId(authorization, accessToken);
        return new AuthorizationSession(
                authorization.getId(),
                tenantId,
                authorization.getPrincipalName(),
                authorization.getRegisteredClientId(),
                accessTokenId,
                accessTokenExpiresAt,
                loginContext.grantType(),
                loginContext.deviceId(),
                loginContext.ip(),
                loginContext.userAgent()
        );
    }

    /**
     * 从授权记录解析租户标识。
     */
    public static String resolveTenantId(OAuth2Authorization authorization) {
        if (authorization == null) {
            return "";
        }
        return resolveTenantId(authorization, authorization.getAccessToken());
    }

    private static String resolveTenantId(
            OAuth2Authorization authorization,
            OAuth2Authorization.Token<OAuth2AccessToken> accessToken) {
        Object principal = authorization.getAttribute(Principal.class.getName());
        if (principal instanceof LoginUserAuthenticationToken authToken && authToken.getPrincipal() != null) {
            String tenant = authToken.getPrincipal().tenantId();
            if (tenant != null && !tenant.isBlank()) {
                return tenant.trim();
            }
        }
        Object attrTenant = authorization.getAttribute(ChaosJwtClaims.TENANT_ID);
        if (attrTenant instanceof String text && !text.isBlank()) {
            return text.trim();
        }
        if (accessToken != null && accessToken.getClaims() != null) {
            Object claimTenant = accessToken.getClaims().get(ChaosJwtClaims.TENANT_ID);
            if (claimTenant != null && !claimTenant.toString().isBlank()) {
                return claimTenant.toString().trim();
            }
        }
        return "";
    }
}
