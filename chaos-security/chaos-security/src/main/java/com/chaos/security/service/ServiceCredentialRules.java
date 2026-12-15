package com.chaos.security.service;

import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.oauth2.LoginUserOpaqueTokenPrincipal;
import java.util.Map;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;

/**
 * “纯服务凭据”判定规则，{@link ServiceTokenGuard} 与 {@link ServiceDelegationFilter} 共用，避免两处口径不一致。
 *
 * <ul>
 *     <li>自包含 JWT：不得携带 {@code userId}，且 {@code grantType}（缺省时取 {@code grant_type}）必须是
 *     {@code client_credentials}；缺失 grant type 的 JWT 不视为服务令牌。</li>
 *     <li>Opaque introspection：主体不是终端用户主体、不得携带 {@code userId}，grant type 若存在必须是
 *     {@code client_credentials}（标准 introspection 响应不含 grant type，chaos 授权服务器会写入）。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
final class ServiceCredentialRules {

    private ServiceCredentialRules() {
    }

    /**
     * 自包含 JWT 是否为纯客户端凭证令牌。
     */
    static boolean isPureServiceJwt(Map<String, Object> claims) {
        return claims != null && !hasUserId(claims) && isClientCredentials(grantType(claims));
    }

    /**
     * Opaque introspection 认证结果是否为纯客户端凭证令牌。
     */
    static boolean isPureServiceOpaque(BearerTokenAuthentication authentication) {
        if (authentication == null || authentication.getPrincipal() instanceof LoginUserOpaqueTokenPrincipal) {
            return false;
        }
        Map<String, Object> attributes = authentication.getTokenAttributes();
        if (attributes == null || hasUserId(attributes)) {
            return false;
        }
        Object grantType = grantType(attributes);
        return grantType == null || isClientCredentials(grantType);
    }

    /**
     * 是否携带非空终端用户 ID。
     */
    static boolean hasUserId(Map<String, Object> attributes) {
        if (attributes == null) {
            return false;
        }
        Object raw = attributes.get(ChaosJwtClaims.USER_ID);
        return raw != null && !String.valueOf(raw).isBlank();
    }

    private static Object grantType(Map<String, Object> attributes) {
        return attributes.containsKey(ChaosJwtClaims.GRANT_TYPE)
                ? attributes.get(ChaosJwtClaims.GRANT_TYPE)
                : attributes.get("grant_type");
    }

    private static boolean isClientCredentials(Object grantType) {
        return AuthorizationGrantType.CLIENT_CREDENTIALS.getValue().equals(grantType);
    }
}
