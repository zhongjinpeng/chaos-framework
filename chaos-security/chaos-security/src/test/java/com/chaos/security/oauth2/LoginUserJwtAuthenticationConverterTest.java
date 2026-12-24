package com.chaos.security.oauth2;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * LoginUser JWT 转换测试。
 */
class LoginUserJwtAuthenticationConverterTest {

    private final LoginUserJwtAuthenticationConverter converter = new LoginUserJwtAuthenticationConverter();

    /**
     * 使用 chaos 授权中心 claim 构造 LoginUser。
     */
    @Test
    void convertShouldReadChaosClaims() {
        Jwt jwt = Jwt.withTokenValue("access-token")
                .header("alg", "RS256")
                .claim(ChaosJwtClaims.USER_ID, "1001")
                .claim(ChaosJwtClaims.USERNAME, "michael")
                .claim(ChaosJwtClaims.TENANT_ID, "tenant-a")
                .claim(ChaosJwtClaims.ROLES, List.of("admin"))
                .claim(ChaosJwtClaims.PERMISSIONS, List.of("order:read"))
                .build();

        JwtAuthenticationToken authentication = (JwtAuthenticationToken) converter.convert(jwt);
        LoginUser loginUser = (LoginUser) authentication.getPrincipal();

        assertThat(loginUser.userId()).isEqualTo("1001");
        assertThat(loginUser.username()).isEqualTo("michael");
        assertThat(loginUser.tenantId()).isEqualTo("tenant-a");
        assertThat(loginUser.roles()).containsExactly("admin");
        assertThat(loginUser.permissions()).containsExactly("order:read");
        assertThat(authentication.getAuthorities())
                .extracting(Object::toString)
                .contains("ROLE_admin", "order:read");
    }

    /**
     * 权限编码不能冒充角色或作用域 authority：hasRole('admin') / hasAuthority('SCOPE_internal.delegate') 不会被骗过。
     */
    @Test
    void permissionCodesMustNotBecomeRoleOrScopeAuthorities() {
        Jwt jwt = Jwt.withTokenValue("access-token")
                .header("alg", "RS256")
                .claim(ChaosJwtClaims.USER_ID, "1001")
                .claim(ChaosJwtClaims.ROLES, List.of("viewer"))
                .claim(ChaosJwtClaims.PERMISSIONS,
                        List.of("order:read", "ROLE_admin", "SCOPE_internal.delegate", " role_ops"))
                .build();

        JwtAuthenticationToken authentication = (JwtAuthenticationToken) converter.convert(jwt);

        assertThat(authentication.getAuthorities())
                .extracting(Object::toString)
                .containsExactlyInAnyOrder("ROLE_viewer", "order:read");
        // LoginUser 里仍保留原始权限编码，@Permission 的精确匹配不受影响。
        assertThat(((LoginUser) authentication.getPrincipal()).permissions()).contains("ROLE_admin");
    }

    /**
     * 非 chaos JWT 没有 username 时，使用 subject 兜底。
     */
    @Test
    void convertShouldFallbackToSubject() {
        Jwt jwt = Jwt.withTokenValue("access-token")
                .header("alg", "RS256")
                .subject("1001")
                .claim(ChaosJwtClaims.ROLES, "admin, auditor")
                .claim(ChaosJwtClaims.PERMISSIONS, "order:read,order:write")
                .build();

        JwtAuthenticationToken authentication = (JwtAuthenticationToken) converter.convert(jwt);
        LoginUser loginUser = (LoginUser) authentication.getPrincipal();

        assertThat(loginUser.userId()).isEqualTo("1001");
        assertThat(loginUser.username()).isEqualTo("1001");
        assertThat(loginUser.roles()).containsExactlyInAnyOrder("admin", "auditor");
        assertThat(loginUser.permissions()).containsExactlyInAnyOrder("order:read", "order:write");
    }

    /**
     * client_credentials 机器令牌无 userId 时不得伪装为 LoginUser，且 scope/scp 应映射为 SCOPE_* 权限。
     */
    @Test
    void convertShouldMapScopesAndKeepJwtPrincipalForPureClientCredentialsToken() {
        Jwt serviceJwt = Jwt.withTokenValue("svc-token")
                .header("alg", "RS256")
                .subject("order-client")
                .claim(ChaosJwtClaims.GRANT_TYPE, "client_credentials")
                .claim(ChaosJwtClaims.CLIENT_ID, "order-client")
                .claim(ChaosJwtClaims.SCOPE, "inventory:read inventory:write")
                .claim(ChaosJwtClaims.SCP, List.of("audit:write"))
                .build();

        JwtAuthenticationToken authentication = (JwtAuthenticationToken) converter.convert(serviceJwt);

        assertThat(authentication.getPrincipal()).isInstanceOf(Jwt.class).isNotInstanceOf(LoginUser.class);
        assertThat(authentication.getName()).isEqualTo("order-client");
        assertThat(authentication.getAuthorities())
                .extracting(Object::toString)
                .containsExactlyInAnyOrder("SCOPE_inventory:read", "SCOPE_inventory:write", "SCOPE_audit:write");
    }

    @Test
    void entryPointShouldReportLowCardinalityResourceServerAuthFailedMetrics() throws Exception {
        List<String> recorded = new ArrayList<>();
        ChaosBearerTokenAuthenticationEntryPoint entryPoint = new ChaosBearerTokenAuthenticationEntryPoint(
                (name, tags) -> recorded.add(name + ":" + String.join(",", tags)));

        MockHttpServletResponse missingResp = new MockHttpServletResponse();
        entryPoint.commence(new MockHttpServletRequest(), missingResp,
                new InsufficientAuthenticationException("Full authentication is required"));
        assertThat(missingResp.getStatus()).isEqualTo(401);

        MockHttpServletResponse invalidResp = new MockHttpServletResponse();
        entryPoint.commence(new MockHttpServletRequest(), invalidResp,
                new InvalidBearerTokenException("Jwt expired"));
        assertThat(invalidResp.getStatus()).isEqualTo(401);

        assertThat(recorded).containsExactly(
                ChaosMeterNames.SECURITY_AUTH_FAILED + ":source,resource-server,reason,missing-token",
                ChaosMeterNames.SECURITY_AUTH_FAILED + ":source,resource-server,reason,invalid-token");
    }
}
