package com.chaos.security.oauth2;

import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * 将 JWT claim 转换为框架统一的 {@link LoginUser} 主体（或保持纯服务凭证令牌的原始主体）。
 *
 * <p>当令牌包含 {@code scope} / {@code scp} 时，统一映射为 {@code SCOPE_*} 权限；
 * 当 {@code grantType == "client_credentials"} 且未携带终端用户 {@code userId} claim 时，
 * 保留原始 {@link JwtAuthenticationToken}（主体为 {@link Jwt}），不将机器 {@code clientId}
 * 伪装成人类 {@link LoginUser}，防止污染审计人与请求上下文。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class LoginUserJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    /**
     * 读取授权中心写入的用户、租户、角色、权限与作用域 claim。
     */
    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        Set<String> roles = ChaosJwtClaims.asStringSet(jwt.getClaims().get(ChaosJwtClaims.ROLES));
        Set<String> permissions = ChaosJwtClaims.asStringSet(jwt.getClaims().get(ChaosJwtClaims.PERMISSIONS));
        Set<String> scopes = new LinkedHashSet<>();
        scopes.addAll(ChaosJwtClaims.asScopeSet(jwt.getClaims().get(ChaosJwtClaims.SCOPE)));
        scopes.addAll(ChaosJwtClaims.asScopeSet(jwt.getClaims().get(ChaosJwtClaims.SCP)));

        Set<SimpleGrantedAuthority> authorities = new HashSet<>();
        roles.stream()
                .map(role -> role.startsWith("ROLE_") ? role : "ROLE_" + role)
                .map(SimpleGrantedAuthority::new)
                .forEach(authorities::add);
        // 权限编码不能冒充 ROLE_ / SCOPE_ authority，见 PermissionAuthorities。
        authorities.addAll(PermissionAuthorities.toAuthorities(permissions));
        scopes.stream()
                .map(scope -> scope.startsWith("SCOPE_") ? scope : "SCOPE_" + scope)
                .map(SimpleGrantedAuthority::new)
                .forEach(authorities::add);

        String grantType = firstNonBlank(
                jwt.getClaimAsString(ChaosJwtClaims.GRANT_TYPE),
                jwt.getClaimAsString("grant_type"));
        String explicitUserId = jwt.getClaimAsString(ChaosJwtClaims.USER_ID);
        if (AuthorizationGrantType.CLIENT_CREDENTIALS.getValue().equals(grantType)
                && (explicitUserId == null || explicitUserId.isBlank())) {
            String principalName = firstNonBlank(
                    jwt.getClaimAsString(ChaosJwtClaims.CLIENT_ID),
                    jwt.getClaimAsString("client_id"),
                    jwt.getSubject());
            return new JwtAuthenticationToken(jwt, authorities, principalName);
        }

        String userId = firstNonBlank(explicitUserId, jwt.getSubject());
        String username = firstNonBlank(
                jwt.getClaimAsString(ChaosJwtClaims.USERNAME),
                jwt.getClaimAsString(ChaosJwtClaims.PREFERRED_USERNAME),
                userId
        );
        LoginUser loginUser = new LoginUser(
                userId,
                username,
                jwt.getClaimAsString(ChaosJwtClaims.TENANT_ID),
                roles,
                permissions
        );
        return new JwtAuthenticationToken(jwt, authorities, loginUser.username()) {
            @Override
            public Object getPrincipal() {
                return loginUser;
            }
        };
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
