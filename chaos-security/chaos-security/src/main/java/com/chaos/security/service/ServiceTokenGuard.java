package com.chaos.security.service;

import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.oauth2.LoginUserOpaqueTokenPrincipal;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2TokenIntrospectionClaimNames;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * 校验当前请求的服务令牌身份及作用域（同时兼容自包含 JWT 与 Opaque Introspection 模式）。
 *
 * <p>资源服务器须先完成验签或 introspection 校验。本类只接受已认证的纯客户端凭证令牌
 * （{@link JwtAuthenticationToken} 或 {@link BearerTokenAuthentication}），不读取请求头，
 * 也不将终端用户令牌或服务委托身份当作客户端凭证令牌。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ServiceTokenGuard {

    private ServiceTokenGuard() {
    }

    /**
     * 要求服务令牌包含指定作用域，并返回其非空客户端标识。
     *
     * @param scope 单个 OAuth2 scope，精确匹配，不进行权限通配
     * @return 已验证令牌中的客户端标识，不为 null
     * @throws IllegalArgumentException scope 为空或不是合法的单个作用域
     * @throws AccessDeniedException 未认证、不是客户端凭证令牌、客户端标识缺失或作用域不匹配
     */
    public static String require(String scope) {
        if (!validScope(scope)) {
            throw new IllegalArgumentException("scope 必须是单个非空 OAuth2 作用域");
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new AccessDeniedException("需要已认证的服务令牌");
        }
        if (authentication instanceof JwtAuthenticationToken jwtAuthentication) {
            return verifyJwt(jwtAuthentication, scope);
        }
        if (authentication instanceof BearerTokenAuthentication bearerAuthentication) {
            return verifyOpaque(bearerAuthentication, scope);
        }
        throw new AccessDeniedException("需要已认证的服务令牌");
    }

    private static String verifyJwt(JwtAuthenticationToken jwtAuthentication, String requiredScope) {
        Map<String, Object> claims = jwtAuthentication.getToken().getClaims();
        if (hasUserId(claims)) {
            throw new AccessDeniedException("需要纯客户端凭证令牌，不能使用终端用户令牌");
        }
        Object rawGrantType = claims.containsKey(ChaosJwtClaims.GRANT_TYPE)
                ? claims.get(ChaosJwtClaims.GRANT_TYPE)
                : claims.get("grant_type");
        if (!AuthorizationGrantType.CLIENT_CREDENTIALS.getValue().equals(rawGrantType)) {
            throw new AccessDeniedException("需要客户端凭证令牌及客户端标识");
        }
        String clientId = resolveClientId(claims);
        if (clientId == null) {
            throw new AccessDeniedException("需要客户端凭证令牌及客户端标识");
        }
        Object rawScope = claims.containsKey(OAuth2ParameterNames.SCOPE)
                ? claims.get(OAuth2ParameterNames.SCOPE)
                : claims.get(ChaosJwtClaims.SCP);
        if (!containsScope(rawScope, requiredScope)) {
            throw new AccessDeniedException("服务令牌缺少所需作用域");
        }
        return clientId;
    }

    private static String verifyOpaque(BearerTokenAuthentication bearerAuthentication, String requiredScope) {
        if (bearerAuthentication.getPrincipal() instanceof LoginUserOpaqueTokenPrincipal) {
            throw new AccessDeniedException("需要纯客户端凭证令牌，不能使用终端用户令牌");
        }
        Map<String, Object> attributes = bearerAuthentication.getTokenAttributes();
        if (hasUserId(attributes)) {
            throw new AccessDeniedException("需要纯客户端凭证令牌，不能使用终端用户令牌");
        }
        Object rawGrantType = attributes.containsKey(ChaosJwtClaims.GRANT_TYPE)
                ? attributes.get(ChaosJwtClaims.GRANT_TYPE)
                : attributes.get("grant_type");
        if (rawGrantType != null && !AuthorizationGrantType.CLIENT_CREDENTIALS.getValue().equals(rawGrantType)) {
            throw new AccessDeniedException("需要客户端凭证令牌及客户端标识");
        }
        String clientId = resolveClientId(attributes);
        if (clientId == null) {
            throw new AccessDeniedException("需要客户端凭证令牌及客户端标识");
        }
        Set<String> tokenScopes = bearerAuthentication.getToken() == null
                ? Set.of()
                : bearerAuthentication.getToken().getScopes();
        boolean matched;
        if (tokenScopes != null && !tokenScopes.isEmpty()) {
            matched = containsScope(tokenScopes, requiredScope);
        } else {
            Object rawScope = attributes.containsKey(OAuth2ParameterNames.SCOPE)
                    ? attributes.get(OAuth2ParameterNames.SCOPE)
                    : attributes.get(ChaosJwtClaims.SCP);
            matched = containsScope(rawScope, requiredScope);
        }
        if (!matched) {
            throw new AccessDeniedException("服务令牌缺少所需作用域");
        }
        return clientId;
    }

    private static boolean hasUserId(Map<String, Object> attributes) {
        if (attributes == null) {
            return false;
        }
        Object raw = attributes.get(ChaosJwtClaims.USER_ID);
        return raw != null && !String.valueOf(raw).isBlank();
    }

    private static String resolveClientId(Map<String, Object> attributes) {
        if (attributes == null) {
            return null;
        }
        Object raw = attributes.containsKey(ChaosJwtClaims.CLIENT_ID)
                ? attributes.get(ChaosJwtClaims.CLIENT_ID)
                : attributes.get(OAuth2TokenIntrospectionClaimNames.CLIENT_ID);
        if (raw instanceof String clientId && !clientId.isBlank()) {
            return clientId;
        }
        return null;
    }

    private static boolean containsScope(Object claim, String requiredScope) {
        Collection<?> scopes;
        if (claim instanceof String value) {
            if (value.isBlank()) {
                return false;
            }
            scopes = Arrays.asList(value.trim().split(" +"));
        } else if (claim instanceof Collection<?> values) {
            scopes = values;
        } else {
            return false;
        }
        return scopes.stream().allMatch(value -> value instanceof String scope && validScope(scope))
                && scopes.contains(requiredScope);
    }

    private static boolean validScope(String scope) {
        // RFC 6749 scope-token：可打印 ASCII，排除空格、双引号和反斜杠。
        return scope != null && !scope.isEmpty()
                && scope.chars().allMatch(c -> c == 0x21 || (c >= 0x23 && c <= 0x5b) || (c >= 0x5d && c <= 0x7e));
    }
}
