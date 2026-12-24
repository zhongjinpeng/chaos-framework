package com.chaos.authorization.oidc;

import java.util.Objects;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 只让拥有指定作用域的客户端调用令牌内省端点。
 *
 * <p>内省结果里有用户、租户、角色与权限，而 Spring Authorization Server 的内省端点只要求客户端通过认证，
 * 任何一个登录客户端都能拿去查别人的令牌。本类包在内省认证提供者外面：客户端认证通过后先核对它登记的作用域，
 * 不满足时以 {@code insufficient_scope} 拒绝，满足时原样委托。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class ScopeRestrictedIntrospectionAuthenticationProvider implements AuthenticationProvider {

    private final AuthenticationProvider delegate;

    private final String requiredScope;

    /**
     * 创建带作用域限制的内省认证提供者。
     *
     * @param delegate 被包装的内省认证提供者
     * @param requiredScope 客户端必须拥有的作用域
     */
    public ScopeRestrictedIntrospectionAuthenticationProvider(AuthenticationProvider delegate, String requiredScope) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        if (requiredScope == null || requiredScope.isBlank()) {
            throw new IllegalArgumentException("requiredScope must not be blank");
        }
        this.requiredScope = requiredScope.trim();
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        if (authentication instanceof OAuth2TokenIntrospectionAuthenticationToken introspection) {
            RegisteredClient client = introspection.getPrincipal() instanceof OAuth2ClientAuthenticationToken principal
                    && principal.isAuthenticated() ? principal.getRegisteredClient() : null;
            if (client == null) {
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
            }
            if (!client.getScopes().contains(requiredScope)) {
                throw new OAuth2AuthenticationException(new OAuth2Error(
                        OAuth2ErrorCodes.INSUFFICIENT_SCOPE, "client is not allowed to introspect tokens", null));
            }
        }
        return delegate.authenticate(authentication);
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return delegate.supports(authentication);
    }
}
