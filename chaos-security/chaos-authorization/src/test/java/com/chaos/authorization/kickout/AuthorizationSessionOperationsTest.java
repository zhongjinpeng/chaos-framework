package com.chaos.authorization.kickout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.audit.AuditAction;
import com.chaos.authorization.actuate.AuthorizationSessionsEndpoint;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.test.audit.CapturingAuditEventPublisher;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * {@link AuthorizationSessionOperations} 与 {@link AuthorizationSessionsEndpoint} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class AuthorizationSessionOperationsTest {

    @Test
    void shouldQueryAndForceOfflineByUserTenantAndAuthorizationIdWithJwtBlacklist() {
        InMemoryOAuth2AuthorizationService authService = new InMemoryOAuth2AuthorizationService();
        InMemoryAuthorizationSessionRegistry registry = new InMemoryAuthorizationSessionRegistry();
        Set<String> revokedJtis = new HashSet<>();
        JwtRevocationService revocationService = new JwtRevocationService() {
            @Override
            public void revoke(String tokenId, Duration ttl) {
                revokedJtis.add(tokenId);
            }

            @Override
            public boolean isRevoked(String tokenId) {
                return revokedJtis.contains(tokenId);
            }
        };
        CapturingAuditEventPublisher publisher = new CapturingAuditEventPublisher();
        AuthorizationSessionOperations operations =
                new AuthorizationSessionOperations(authService, registry, revocationService, publisher);
        AuthorizationSessionsEndpoint endpoint = new AuthorizationSessionsEndpoint(operations);

        RegisteredClient client = RegisteredClient.withId("client-1")
                .clientId("chaos-client")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .build();

        OAuth2Authorization a1 = saveSession(authService, registry, client, "auth-a1", "tenant-a", "1001", "jti-a1");
        OAuth2Authorization a2 = saveSession(authService, registry, client, "auth-a2", "tenant-a", "1002", "jti-a2");
        OAuth2Authorization b1 = saveSession(authService, registry, client, "auth-b1", "tenant-b", "1001", "jti-b1");
        assertThat(a1).isNotNull();
        assertThat(a2).isNotNull();
        assertThat(b1).isNotNull();

        Map<String, Object> queryA = endpoint.sessions("tenant-a", null);
        assertThat(queryA).containsEntry("count", 2).containsEntry("limit", AuthorizationSessionsEndpoint.MAX_LIMIT);

        Map<String, Object> limitedQueryA = endpoint.sessions("tenant-a", null, 1);
        assertThat(limitedQueryA).containsEntry("count", 1).containsEntry("limit", 1);

        Map<String, Object> cappedQueryA = endpoint.sessions("tenant-a", null, 5_000);
        assertThat(cappedQueryA).containsEntry("count", 2).containsEntry("limit", AuthorizationSessionsEndpoint.MAX_LIMIT);

        assertThatThrownBy(() -> endpoint.sessions(null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tenantId or userId");
        assertThatThrownBy(() -> endpoint.sessions("tenant-a", null, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("limit");

        // 按 (tenant-a, 1001) 下线，只踢掉 auth-a1，不影响 tenant-b 的同号用户 1001
        Map<String, Object> userRevoke = endpoint.revoke("tenant-a", "1001", null);
        assertThat(userRevoke).containsEntry("mode", "user").containsEntry("revoked", 1);
        assertThat(revokedJtis).containsExactly("jti-a1");
        assertThat(authService.findById("auth-b1")).isNotNull();

        // 按整个 tenant-a 强制下线剩余会话 auth-a2
        Map<String, Object> tenantRevoke = endpoint.revoke("tenant-a", null, null);
        assertThat(tenantRevoke).containsEntry("mode", "tenant").containsEntry("revoked", 1);
        assertThat(revokedJtis).containsExactlyInAnyOrder("jti-a1", "jti-a2");

        // 按单条 authorizationId 强制下线 auth-b1
        Map<String, Object> singleRevoke = endpoint.revoke(null, null, "auth-b1");
        assertThat(singleRevoke).containsEntry("mode", "authorization").containsEntry("revoked", 1);
        assertThat(revokedJtis).containsExactlyInAnyOrder("jti-a1", "jti-a2", "jti-b1");
        assertThat(publisher.events()).hasSize(3)
                .allSatisfy(event -> assertThat(event.action()).isEqualTo(AuditAction.AUTH_TOKEN_REVOKE));

        assertThatThrownBy(() -> endpoint.revoke(null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static OAuth2Authorization saveSession(
            InMemoryOAuth2AuthorizationService authService,
            InMemoryAuthorizationSessionRegistry registry,
            RegisteredClient client,
            String id,
            String tenantId,
            String userId,
            String jti) {
        OAuth2AccessToken accessToken = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                "raw-" + id,
                Instant.now(),
                Instant.now().plusSeconds(600));
        OAuth2Authorization authorization = OAuth2Authorization.withRegisteredClient(client)
                .id(id)
                .principalName(userId)
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .attribute(ChaosJwtClaims.TENANT_ID, tenantId)
                .attribute(AuthorizationSessionAttributes.LOGIN_CONTEXT,
                        new AuthorizationLoginContext("password", "dev-1", "127.0.0.1", "JUnit"))
                .token(accessToken, metadata -> metadata.put(
                        OAuth2Authorization.Token.CLAIMS_METADATA_NAME,
                        Map.of("jti", jti)))
                .build();
        authService.save(authorization);
        registry.save(authorization);
        return authorization;
    }
}
