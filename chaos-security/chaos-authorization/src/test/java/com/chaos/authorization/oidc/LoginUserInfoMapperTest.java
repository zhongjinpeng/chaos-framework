package com.chaos.authorization.oidc;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

class LoginUserInfoMapperTest {

    private final OAuth2Authorization authorization = OidcTestFixtures.authorization(
            OidcTestFixtures.client("app", null, "openid", "profile"), "a-1", "access-1",
            Instant.now().plusSeconds(300), true);

    @Test
    void shouldReturnSubjectAndTenantByDefault() {
        Map<String, Object> claims = new LoginUserInfoMapper(null).claims(authorization, Set.of("openid"));

        assertThat(claims).containsOnly(Map.entry("sub", "1001"), Map.entry("tenantId", "tenant-a"));
    }

    @Test
    void shouldAddUsernameForProfileScope() {
        Map<String, Object> claims = new LoginUserInfoMapper(null).claims(authorization, Set.of("openid", "profile"));

        assertThat(claims).containsEntry("preferred_username", "alice");
    }

    /**
     * 角色、权限默认不返回，由应用按授权范围补充。
     */
    @Test
    void shouldApplyCustomizers() {
        OidcUserInfoClaimsCustomizer customizer = (user, auth, scopes, claims) -> {
            if (scopes.contains("profile")) {
                claims.put("roles", user.roles());
            }
        };

        Map<String, Object> claims = new LoginUserInfoMapper(List.of(customizer))
                .claims(authorization, Set.of("openid", "profile"));

        assertThat(claims).containsEntry("roles", Set.of("user")).doesNotContainKey("permissions");
    }
}
