package com.chaos.authorization.grant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEvent;
import com.chaos.authorization.kickout.AuthorizationKickoutService;
import com.chaos.authorization.kickout.AuthorizationSession;
import com.chaos.authorization.kickout.InMemoryAuthorizationSessionRegistry;
import com.chaos.authorization.kickout.NoopAuthorizationKickoutService;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import com.chaos.security.api.auth.LoginUser;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

/**
 * 授权码换出的令牌必须进入会话索引并写登录审计。
 */
class ChaosAuthorizationCodeAuthenticationProviderTest {

    private static final String REDIRECT_URI = "https://app.example.com/callback";

    private final RegisteredClient client = RegisteredClient.withId("client-1")
            .clientId("app-client")
            .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
            .clientSecret("{noop}secret")
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri(REDIRECT_URI)
            .scope("read")
            .clientSettings(ClientSettings.builder().requireProofKey(false).build())
            .build();

    private final LoginUser alice = new LoginUser("1001", "alice", "tenant-a", Set.of("user"), Set.of());

    private final List<AuditEvent> events = new ArrayList<>();

    @BeforeEach
    void useAuthorizationServerContext() {
        AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return "https://auth.example.com";
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return AuthorizationServerSettings.builder().build();
            }
        });
    }

    @AfterEach
    void resetContext() {
        AuthorizationServerContextHolder.resetContext();
    }

    @Test
    void shouldRegisterSessionAndAuditLoginAfterCodeExchange() {
        InMemoryOAuth2AuthorizationService authorizationService = new InMemoryOAuth2AuthorizationService();
        InMemoryAuthorizationSessionRegistry sessionRegistry = new InMemoryAuthorizationSessionRegistry();
        authorizationService.save(pendingAuthorization("code-1"));
        ChaosAuthorizationCodeAuthenticationProvider provider = new ChaosAuthorizationCodeAuthenticationProvider(
                authorizationService, accessTokenGenerator(), new NoopAuthorizationKickoutService(),
                sessionRegistry, events::add);

        provider.authenticate(codeRequest("code-1", Map.of("ip", "203.0.113.9", "user_agent", "JUnit")));

        Set<AuthorizationSession> sessions = sessionRegistry.findByPrincipal("1001");
        assertThat(sessions).hasSize(1);
        AuthorizationSession session = sessions.iterator().next();
        assertThat(session.tenantId()).isEqualTo("tenant-a");
        assertThat(session.grantType()).isEqualTo("authorization_code");
        assertThat(session.ip()).isEqualTo("203.0.113.9");

        OAuth2Authorization saved = authorizationService.findByToken("access-1", OAuth2TokenType.ACCESS_TOKEN);
        assertThat(AuthorizationLoginContext.fromAttributes(saved.getAttributes()).userAgent()).isEqualTo("JUnit");
        assertThat(AuthorizationSessionAttributes.sessionStartedAt(saved)).isPresent();

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.action()).isEqualTo(AuditAction.AUTH_LOGIN_SUCCESS);
            assertThat(event.principalId()).isEqualTo("1001");
            assertThat(event.tenantId()).isEqualTo("tenant-a");
            assertThat(event.clientId()).isEqualTo("app-client");
        });
    }

    /**
     * 会话起始时间取统一登录会话的认证时间，而不是换令牌的时间。
     */
    @Test
    void shouldStartSessionAtSsoAuthenticationTime() {
        InMemoryOAuth2AuthorizationService authorizationService = new InMemoryOAuth2AuthorizationService();
        Instant authTime = Instant.now().minusSeconds(3600);
        authorizationService.save(OAuth2Authorization.from(pendingAuthorization("code-1"))
                .attribute(AuthorizationSessionAttributes.AUTH_TIME, authTime.getEpochSecond())
                .build());
        ChaosAuthorizationCodeAuthenticationProvider provider = new ChaosAuthorizationCodeAuthenticationProvider(
                authorizationService, accessTokenGenerator(), new NoopAuthorizationKickoutService(),
                new InMemoryAuthorizationSessionRegistry(), events::add);

        provider.authenticate(codeRequest("code-1", Map.of()));

        OAuth2Authorization saved = authorizationService.findByToken("access-1", OAuth2TokenType.ACCESS_TOKEN);
        assertThat(AuthorizationSessionAttributes.sessionStartedAt(saved))
                .contains(Instant.ofEpochSecond(authTime.getEpochSecond()));
    }

    @Test
    void shouldAuditFailureWhenCodeIsInvalid() {
        ChaosAuthorizationCodeAuthenticationProvider provider = new ChaosAuthorizationCodeAuthenticationProvider(
                new InMemoryOAuth2AuthorizationService(), accessTokenGenerator(),
                new NoopAuthorizationKickoutService(), new InMemoryAuthorizationSessionRegistry(), events::add);

        assertThatThrownBy(() -> provider.authenticate(codeRequest("unknown", Map.of("ip", "203.0.113.9"))))
                .isInstanceOf(OAuth2AuthenticationException.class);

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.action()).isEqualTo(AuditAction.AUTH_LOGIN_FAILURE);
            assertThat(event.clientId()).isEqualTo("app-client");
        });
    }

    /**
     * 登记失败时撤回刚签发的授权：不能留下索引之外的令牌。
     */
    @Test
    void shouldRemoveIssuedAuthorizationWhenRegistrationFails() {
        InMemoryOAuth2AuthorizationService authorizationService = new InMemoryOAuth2AuthorizationService();
        authorizationService.save(pendingAuthorization("code-1"));
        InMemoryAuthorizationSessionRegistry sessionRegistry = spy(new InMemoryAuthorizationSessionRegistry());
        doThrow(new IllegalStateException("redis down")).when(sessionRegistry).save(any(OAuth2Authorization.class));
        ChaosAuthorizationCodeAuthenticationProvider provider = new ChaosAuthorizationCodeAuthenticationProvider(
                authorizationService, accessTokenGenerator(), new NoopAuthorizationKickoutService(),
                sessionRegistry, events::add);

        assertThatThrownBy(() -> provider.authenticate(codeRequest("code-1", Map.of())))
                .isInstanceOf(OAuth2AuthenticationException.class);

        assertThat(authorizationService.findByToken("access-1", OAuth2TokenType.ACCESS_TOKEN)).isNull();
        assertThat(events).isEmpty();
    }

    /**
     * 默认不参与互踢，开启后才按互踢范围处理旧会话。
     */
    @Test
    void shouldKickoutOnlyWhenEnabled() {
        AuthorizationKickoutService kickoutService = mock(AuthorizationKickoutService.class);
        OAuth2AuthorizationService authorizationService = new InMemoryOAuth2AuthorizationService();
        authorizationService.save(pendingAuthorization("code-1"));
        authorizationService.save(pendingAuthorization("code-2"));
        ChaosAuthorizationCodeAuthenticationProvider provider = new ChaosAuthorizationCodeAuthenticationProvider(
                authorizationService, accessTokenGenerator(), kickoutService,
                new InMemoryAuthorizationSessionRegistry(), events::add);

        provider.authenticate(codeRequest("code-1", Map.of()));
        verify(kickoutService, never()).kickout(any(), any(), any(), any());

        provider.setKickoutEnabled(true);
        provider.authenticate(codeRequest("code-2", Map.of()));
        verify(kickoutService).kickout(any(), any(), any(), any());
    }

    private OAuth2Authorization pendingAuthorization(String code) {
        OAuth2AuthorizationRequest request = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://auth.example.com/oauth2/authorize")
                .clientId(client.getClientId())
                .redirectUri(REDIRECT_URI)
                .scopes(Set.of("read"))
                .build();
        Instant now = Instant.now();
        return OAuth2Authorization.withRegisteredClient(client)
                .id("authorization-" + code)
                .principalName(alice.userId())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizedScopes(Set.of("read"))
                .attribute(Principal.class.getName(), new LoginUserAuthenticationToken(alice))
                .attribute(OAuth2AuthorizationRequest.class.getName(), request)
                .token(new OAuth2AuthorizationCode(code, now, now.plusSeconds(300)))
                .build();
    }

    private OAuth2AuthorizationCodeAuthenticationToken codeRequest(String code, Map<String, Object> parameters) {
        OAuth2ClientAuthenticationToken clientPrincipal = new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "{noop}secret");
        return new OAuth2AuthorizationCodeAuthenticationToken(code, clientPrincipal, REDIRECT_URI, parameters);
    }

    @SuppressWarnings("unchecked")
    private static OAuth2TokenGenerator<OAuth2Token> accessTokenGenerator() {
        OAuth2TokenGenerator<OAuth2Token> tokenGenerator = mock(OAuth2TokenGenerator.class);
        when(tokenGenerator.generate(any(OAuth2TokenContext.class))).thenAnswer(invocation -> {
            OAuth2TokenContext context = invocation.getArgument(0);
            if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
                return null;
            }
            return new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-1",
                    Instant.now(), Instant.now().plusSeconds(300));
        });
        return tokenGenerator;
    }
}
