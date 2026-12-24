package com.chaos.authorization.oidc;

import com.chaos.authorization.grant.LoginUserAuthenticationToken;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.StandardClaimNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.oidc.authentication.OidcUserInfoAuthenticationContext;

/**
 * 按授权对象上的登录用户生成 {@code /userinfo} 的返回内容。
 *
 * <p>默认返回 {@code sub}、{@code tenantId}；访问令牌带 {@code profile} 范围时加 {@code preferred_username}。
 * 角色与权限不在其中，需要的应用用 {@link OidcUserInfoClaimsCustomizer} 自行补充。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class LoginUserInfoMapper implements Function<OidcUserInfoAuthenticationContext, OidcUserInfo> {

    private final List<OidcUserInfoClaimsCustomizer> customizers;

    /**
     * 创建用户信息映射器。
     *
     * @param customizers claims 定制器，可为 {@code null}
     */
    public LoginUserInfoMapper(List<OidcUserInfoClaimsCustomizer> customizers) {
        this.customizers = customizers == null ? List.of() : List.copyOf(customizers);
    }

    @Override
    public OidcUserInfo apply(OidcUserInfoAuthenticationContext context) {
        return new OidcUserInfo(claims(context.getAuthorization(), context.getAccessToken().getScopes()));
    }

    /**
     * 生成用户信息 claims。
     *
     * @param authorization 访问令牌所属的授权对象
     * @param scopes 访问令牌的授权范围
     * @return claims
     */
    Map<String, Object> claims(OAuth2Authorization authorization, Set<String> scopes) {
        Set<String> effectiveScopes = scopes == null ? Set.of() : scopes;
        LoginUser user = authorization.getAttribute(Principal.class.getName())
                instanceof LoginUserAuthenticationToken authentication ? authentication.getPrincipal() : null;
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put(StandardClaimNames.SUB, authorization.getPrincipalName());
        if (user != null) {
            claims.put(ChaosJwtClaims.TENANT_ID, user.tenantId() == null ? "" : user.tenantId());
            if (effectiveScopes.contains(OidcScopes.PROFILE) && user.username() != null) {
                claims.put(StandardClaimNames.PREFERRED_USERNAME, user.username());
            }
        }
        customizers.forEach(customizer -> customizer.customize(user, authorization, effectiveScopes, claims));
        return claims;
    }
}
