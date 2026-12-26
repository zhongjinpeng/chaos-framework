package com.chaos.authorization.kickout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.authorization.logout.ChaosLogoutController;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import com.chaos.security.api.token.JwtRevocationService;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 会话结束时，由它派生的授权一并撤销；同一用户的其他会话不受影响。
 */
class DerivedAuthorizationsTest {

    private final InMemoryOAuth2AuthorizationService authorizationService = new InMemoryOAuth2AuthorizationService();

    private final InMemoryAuthorizationSessionRegistry registry = new InMemoryAuthorizationSessionRegistry();

    private final JwtRevocationService revocationService = mock(JwtRevocationService.class);

    @BeforeEach
    void signIn() {
        save("web", null);
        save("delegated", "web");
        save("nested", "delegated");
        save("phone", null);
        save("phone-delegated", "phone");
    }

    @Test
    void logoutShouldRevokeWhatTheSessionDerived() {
        ChaosLogoutController controller = new ChaosLogoutController(authorizationService, registry,
                new AuthorizationTokenRevoker(revocationService), new NoopAuditEventPublisher());

        assertThat(controller.logout("Bearer token-web", null)).containsEntry("revoked", true);

        assertOnlyPhoneIsLeft();
    }

    @Test
    void forcedOfflineOfOneSessionShouldRevokeWhatItDerived() {
        AuthorizationSessionOperations operations =
                new AuthorizationSessionOperations(authorizationService, registry, revocationService);

        assertThat(operations.revokeByAuthorizationId("web", "test")).isTrue();

        assertOnlyPhoneIsLeft();
    }

    private void assertOnlyPhoneIsLeft() {
        assertThat(registry.findByPrincipal("10")).extracting(AuthorizationSession::authorizationId)
                .containsExactlyInAnyOrder("phone", "phone-delegated");
        for (String id : new String[] {"web", "delegated", "nested"}) {
            assertThat(authorizationService.findById(id)).as(id).isNull();
            verify(revocationService).revoke(eq("jti-" + id), any());
        }
        verify(revocationService, never()).revoke(eq("jti-phone-delegated"), any());
    }

    private void save(String id, String parent) {
        RegisteredClient client = RegisteredClient.withId("client").clientId("client")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS).build();
        Instant now = Instant.now();
        OAuth2Authorization.Builder builder = OAuth2Authorization.withRegisteredClient(client).id(id)
                .principalName("10").authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "token-" + id, now,
                                now.plusSeconds(600)),
                        metadata -> metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME,
                                Map.of("jti", "jti-" + id)));
        if (parent != null) {
            builder.attribute(AuthorizationSessionAttributes.PARENT_AUTHORIZATION_ID, parent);
        }
        OAuth2Authorization authorization = builder.build();
        authorizationService.save(authorization);
        registry.save(authorization);
    }
}
