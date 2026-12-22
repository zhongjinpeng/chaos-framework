package com.chaos.authorization.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEvent;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.kickout.AuthorizationSessionOperations;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.kickout.InMemoryAuthorizationSessionRegistry;
import com.chaos.security.api.token.JwtRevocationService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * {@link ChaosTokenRevocationAuthenticationProvider} 单元测试。
 */
class ChaosTokenRevocationAuthenticationProviderTest {

    @Test
    void shouldRevokeTokenRemoveSessionAndPublishAudit() {
        RegisteredClient client = RegisteredClient.withId("client-1")
                .clientId("chaos-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientSecret("{noop}secret")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .build();
        OAuth2AccessToken accessToken = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                "access-token-value",
                Instant.now(),
                Instant.now().plusSeconds(300));
        OAuth2Authorization authorization = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-1")
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .accessToken(accessToken)
                .build();
        InMemoryOAuth2AuthorizationService authService = new InMemoryOAuth2AuthorizationService(authorization);
        AuthorizationSessionRegistry sessionRegistry = mock(AuthorizationSessionRegistry.class);
        JwtRevocationService revocationService = mock(JwtRevocationService.class);
        List<AuditEvent> events = new ArrayList<>();

        ChaosTokenRevocationAuthenticationProvider provider = new ChaosTokenRevocationAuthenticationProvider(
                authService, sessionRegistry, revocationService, events::add);
        assertThat(provider.supports(OAuth2TokenRevocationAuthenticationToken.class)).isTrue();

        OAuth2ClientAuthenticationToken clientPrincipal = new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "{noop}secret");
        OAuth2TokenRevocationAuthenticationToken request = new OAuth2TokenRevocationAuthenticationToken(
                "access-token-value", clientPrincipal, "access_token");

        Authentication result = provider.authenticate(request);
        assertThat(result.isAuthenticated()).isTrue();
        verify(sessionRegistry).remove(authorization);
        assertThat(events).singleElement().satisfies(event ->
                assertThat(event.action()).isEqualTo(AuditAction.AUTH_TOKEN_REVOKE));
    }

    /**
     * 只撤销 access token 时会话仍可刷新，强制下线必须还能找到它；撤销 refresh token 才算会话结束。
     */
    @Test
    void shouldKeepSessionRevocableUntilRefreshTokenIsRevoked() {
        RegisteredClient client = RegisteredClient.withId("client-1")
                .clientId("chaos-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientSecret("{noop}secret")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .build();
        Instant now = Instant.now();
        OAuth2Authorization authorization = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-1")
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .accessToken(new OAuth2AccessToken(
                        OAuth2AccessToken.TokenType.BEARER, "access-1", now, now.plusSeconds(300)))
                .refreshToken(new OAuth2RefreshToken("refresh-1", now, now.plusSeconds(3600)))
                .build();
        InMemoryOAuth2AuthorizationService authService = new InMemoryOAuth2AuthorizationService(authorization);
        InMemoryAuthorizationSessionRegistry registry = new InMemoryAuthorizationSessionRegistry();
        registry.save(authorization);
        ChaosTokenRevocationAuthenticationProvider provider = new ChaosTokenRevocationAuthenticationProvider(
                authService, registry, mock(JwtRevocationService.class), event -> { });
        OAuth2ClientAuthenticationToken principal = new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "{noop}secret");

        provider.authenticate(new OAuth2TokenRevocationAuthenticationToken("access-1", principal, "access_token"));
        assertThat(registry.findByPrincipal("1001")).hasSize(1);

        AuthorizationSessionOperations operations = new AuthorizationSessionOperations(
                authService, registry, mock(JwtRevocationService.class));
        assertThat(operations.revokeByUser(null, "1001")).isEqualTo(1);
        assertThat(authService.findById("auth-1")).isNull();

        authService.save(authorization);
        registry.save(authorization);
        provider.authenticate(new OAuth2TokenRevocationAuthenticationToken("refresh-1", principal, "refresh_token"));
        assertThat(registry.findByPrincipal("1001")).isEmpty();
    }
}
