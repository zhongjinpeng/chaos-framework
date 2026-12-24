package com.chaos.authorization.oidc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2TokenIntrospectionClaimNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OAuth2IntrospectionAuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;

/**
 * 授权服务器校验自己签发的访问令牌：直接查授权存储，不发起 HTTP 内省。
 *
 * <p>授权存储里有每一个已签发的访问令牌，JWT 与不透明令牌都按同一方式校验；已撤销、已过期或查不到的令牌一律拒绝。
 * 只用于授权服务器自身的 {@code /userinfo} 端点。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class LocalAccessTokenIntrospector implements OpaqueTokenIntrospector {

    private final OAuth2AuthorizationService authorizationService;

    /**
     * 创建本地访问令牌校验器。
     *
     * @param authorizationService 授权存储
     */
    public LocalAccessTokenIntrospector(OAuth2AuthorizationService authorizationService) {
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService must not be null");
    }

    @Override
    public OAuth2AuthenticatedPrincipal introspect(String token) {
        OAuth2Authorization authorization = token == null || token.isBlank()
                ? null
                : authorizationService.findByToken(token, OAuth2TokenType.ACCESS_TOKEN);
        OAuth2Authorization.Token<OAuth2AccessToken> accessToken =
                authorization == null ? null : authorization.getAccessToken();
        if (accessToken == null || !accessToken.isActive()) {
            throw new BadOpaqueTokenException("access token is invalid, expired or revoked");
        }
        OAuth2AccessToken value = accessToken.getToken();
        // 只放类型确定的属性：存储里的 claims 经序列化后时间字段的类型不固定，资源服务器按 Instant 读取
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put(OAuth2TokenIntrospectionClaimNames.ACTIVE, true);
        attributes.put(OAuth2TokenIntrospectionClaimNames.SUB, authorization.getPrincipalName());
        if (value.getIssuedAt() != null) {
            attributes.put(OAuth2TokenIntrospectionClaimNames.IAT, value.getIssuedAt());
        }
        if (value.getExpiresAt() != null) {
            attributes.put(OAuth2TokenIntrospectionClaimNames.EXP, value.getExpiresAt());
        }
        List<String> scopes = new ArrayList<>(authorization.getAuthorizedScopes());
        attributes.put(OAuth2TokenIntrospectionClaimNames.SCOPE, scopes);
        List<GrantedAuthority> authorities = new ArrayList<>();
        scopes.forEach(scope -> authorities.add(new SimpleGrantedAuthority("SCOPE_" + scope)));
        return new OAuth2IntrospectionAuthenticatedPrincipal(authorization.getPrincipalName(), attributes, authorities);
    }
}
