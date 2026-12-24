package com.chaos.authorization.oidc;

import com.chaos.authorization.session.AuthorizationSessionAttributes;
import java.time.Instant;
import java.util.Objects;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;

/**
 * 包在授权端点认证提供者外面：签发授权码之后，把统一登录会话的标识与认证时间写到授权对象上。
 *
 * <p>授权码换令牌时浏览器不在场，{@code id_token} 的 {@code sid}、{@code auth_time} 与后端通道登出都要靠
 * 这两个属性找回会话。只包装“授权请求”与“确认授权”两个提供者，其余行为原样委托。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class AuthorizationEndpointSessionBindingProvider implements AuthenticationProvider {

    private static final OAuth2TokenType CODE = new OAuth2TokenType(OAuth2ParameterNames.CODE);

    private final AuthenticationProvider delegate;

    private final OAuth2AuthorizationService authorizationService;

    /**
     * 创建包装提供者。
     *
     * @param delegate 被包装的授权端点认证提供者
     * @param authorizationService 授权存储
     */
    public AuthorizationEndpointSessionBindingProvider(
            AuthenticationProvider delegate,
            OAuth2AuthorizationService authorizationService) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService must not be null");
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        Authentication result = delegate.authenticate(authentication);
        if (result instanceof OAuth2AuthorizationCodeRequestAuthenticationToken codeRequest
                && codeRequest.getAuthorizationCode() != null) {
            AuthorizationEndpointPrincipalFilter.current()
                    .ifPresent(principal -> bind(codeRequest.getAuthorizationCode(), principal));
        }
        return result;
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return delegate.supports(authentication);
    }

    private void bind(OAuth2AuthorizationCode code, AuthorizationEndpointPrincipal principal) {
        if (principal.sessionId().isEmpty() && principal.authenticatedAt() == null) {
            return;
        }
        OAuth2Authorization authorization = authorizationService.findByToken(code.getTokenValue(), CODE);
        if (authorization == null) {
            return;
        }
        OAuth2Authorization.Builder builder = OAuth2Authorization.from(authorization);
        if (!principal.sessionId().isEmpty()) {
            builder.attribute(AuthorizationSessionAttributes.SSO_SESSION_ID, principal.sessionId());
        }
        Instant authenticatedAt = principal.authenticatedAt();
        if (authenticatedAt != null) {
            builder.attribute(AuthorizationSessionAttributes.AUTH_TIME, authenticatedAt.getEpochSecond());
        }
        authorizationService.save(builder.build());
    }
}
