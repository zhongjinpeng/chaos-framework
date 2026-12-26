package com.chaos.authorization.grant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEvent;
import com.chaos.authorization.kickout.AuthorizationKickoutService;
import com.chaos.authorization.kickout.InMemoryAuthorizationSessionRegistry;
import com.chaos.authorization.kickout.NoopAuthorizationKickoutService;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

class ChaosGrantAuthenticationProviderTest {

    @AfterEach
    void resetContext() {
        AuthorizationServerContextHolder.resetContext();
    }

    @Test
    void shouldUseOriginalAuthenticationFailureReasonForAudit() {
        BadCredentialsException cause = new BadCredentialsException("密码错误");
        OAuth2AuthenticationException exception = new OAuth2AuthenticationException(
                new OAuth2Error(
                        OAuth2ErrorCodes.INVALID_GRANT,
                        "username or password is invalid",
                        null
                ),
                cause
        );

        assertThat(ChaosGrantAuthenticationProvider.loginFailureReason(exception))
                .isEqualTo("密码错误");
    }

    @Test
    void shouldKeepDirectAuthenticationFailureReasonForAudit() {
        BadCredentialsException exception = new BadCredentialsException("客户端不允许使用密码登录");

        assertThat(ChaosGrantAuthenticationProvider.loginFailureReason(exception))
                .isEqualTo("客户端不允许使用密码登录");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldAuthenticateGrantIssueTokensRecordKickoutAndAudit() {
        LoginUser loginUser = new LoginUser("1001", "alice", "tenant-a", Set.of("admin"), Set.of("order:create"));
        ChaosGrantAuthenticationHandler handler = new ChaosGrantAuthenticationHandler() {
            @Override
            public AuthorizationGrantType grantType() {
                return ChaosAuthorizationGrantTypes.PASSWORD;
            }

            @Override
            public LoginUser authenticate(Map<String, Object> parameters) {
                if ("bad".equals(parameters.get("password"))) {
                    throw new BadCredentialsException("密码错误");
                }
                return loginUser;
            }
        };

        InMemoryOAuth2AuthorizationService authService = new InMemoryOAuth2AuthorizationService();
        OAuth2TokenGenerator<OAuth2Token> tokenGenerator = mock(OAuth2TokenGenerator.class);
        when(tokenGenerator.generate(any(OAuth2TokenContext.class))).thenAnswer(invocation -> {
            OAuth2TokenContext ctx = invocation.getArgument(0);
            if (OAuth2TokenType.REFRESH_TOKEN.equals(ctx.getTokenType())) {
                return new OAuth2RefreshToken("refresh-1", Instant.now(), Instant.now().plusSeconds(3600));
            }
            return new OAuth2AccessToken(
                    OAuth2AccessToken.TokenType.BEARER, "access-1", Instant.now(), Instant.now().plusSeconds(300));
        });
        AuthorizationKickoutService kickoutService = mock(AuthorizationKickoutService.class);
        List<AuditEvent> events = new ArrayList<>();

        ChaosGrantAuthenticationProvider provider = new ChaosGrantAuthenticationProvider(
                List.of(handler), authService, tokenGenerator, kickoutService, events::add);
        assertThat(provider.supports(ChaosGrantAuthenticationToken.class)).isTrue();

        RegisteredClient client = RegisteredClient.withId("client-1")
                .clientId("chaos-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientSecret("{noop}secret")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .scope("read")
                .build();
        OAuth2ClientAuthenticationToken clientPrincipal = new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "{noop}secret");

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

        ChaosGrantAuthenticationToken request = new ChaosGrantAuthenticationToken(
                ChaosAuthorizationGrantTypes.PASSWORD,
                clientPrincipal,
                Map.of("username", "alice", "password", "good", "scope", "read", "tenant_id", "tenant-a"));

        OAuth2AccessTokenAuthenticationToken response = (OAuth2AccessTokenAuthenticationToken) provider.authenticate(request);
        assertThat(response.getAccessToken().getTokenValue()).isEqualTo("access-1");
        assertThat(response.getRefreshToken()).isNotNull();
        assertThat(response.getAdditionalParameters())
                .containsEntry(ChaosJwtClaims.USER_ID, "1001")
                .containsEntry(ChaosJwtClaims.TENANT_ID, "tenant-a");
        verify(kickoutService).kickout(any(), any(), any(AuthorizationLoginContext.class), anyString());
        verify(kickoutService).record(any(), any(), any(), any(AuthorizationLoginContext.class));
        assertThat(events).singleElement().satisfies(event ->
                assertThat(event.action()).isEqualTo(AuditAction.AUTH_LOGIN_SUCCESS));

        ChaosGrantAuthenticationToken failedRequest = new ChaosGrantAuthenticationToken(
                ChaosAuthorizationGrantTypes.PASSWORD,
                clientPrincipal,
                Map.of("username", "alice", "password", "bad", "tenant_id", "tenant-a"));
        assertThatThrownBy(() -> provider.authenticate(failedRequest))
                .isInstanceOf(BadCredentialsException.class);
        assertThat(events).hasSize(2);
        assertThat(events.get(1).action()).isEqualTo(AuditAction.AUTH_LOGIN_FAILURE);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldIndexActiveSessionEvenWhenKickoutDisabled() {
        LoginUser loginUser = new LoginUser("1001", "alice", "tenant-a", Set.of("user"), Set.of());
        ChaosGrantAuthenticationHandler handler = new ChaosGrantAuthenticationHandler() {
            @Override
            public AuthorizationGrantType grantType() {
                return ChaosAuthorizationGrantTypes.PASSWORD;
            }

            @Override
            public LoginUser authenticate(Map<String, Object> parameters) {
                return loginUser;
            }
        };
        InMemoryOAuth2AuthorizationService authService = new InMemoryOAuth2AuthorizationService();
        InMemoryAuthorizationSessionRegistry sessionRegistry = new InMemoryAuthorizationSessionRegistry();
        OAuth2TokenGenerator<OAuth2Token> tokenGenerator = mock(OAuth2TokenGenerator.class);
        when(tokenGenerator.generate(any(OAuth2TokenContext.class))).thenReturn(
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-1",
                        Instant.now(), Instant.now().plusSeconds(300)));

        ChaosGrantAuthenticationProvider provider = new ChaosGrantAuthenticationProvider(
                List.of(handler),
                authService,
                tokenGenerator,
                new NoopAuthorizationKickoutService(),
                sessionRegistry,
                event -> { });

        RegisteredClient client = RegisteredClient.withId("client-1")
                .clientId("chaos-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientSecret("{noop}secret")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .scope("read")
                .build();
        OAuth2ClientAuthenticationToken clientPrincipal = new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "{noop}secret");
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

        provider.authenticate(new ChaosGrantAuthenticationToken(
                ChaosAuthorizationGrantTypes.PASSWORD, clientPrincipal, Map.of("scope", "read")));

        assertThat(sessionRegistry.findByTenantAndPrincipal("tenant-a", "1001")).hasSize(1);
    }

    /**
     * 平台用户（租户、用户名为空）登录应正常签发，令牌响应里租户为空串。
     */
    @Test
    void shouldIssueTokenForPlatformUserWithoutTenant() {
        LoginUser platformUser = new LoginUser("1", null, null, Set.of(), Set.of());
        ChaosGrantAuthenticationProvider provider = new ChaosGrantAuthenticationProvider(
                List.of(handlerReturning(platformUser)),
                new InMemoryOAuth2AuthorizationService(),
                accessTokenGenerator(),
                new NoopAuthorizationKickoutService(),
                event -> { });
        useAuthorizationServerContext();

        OAuth2AccessTokenAuthenticationToken response =
                (OAuth2AccessTokenAuthenticationToken) provider.authenticate(passwordRequest());

        assertThat(response.getAdditionalParameters())
                .containsEntry(ChaosJwtClaims.USER_ID, "1")
                .containsEntry(ChaosJwtClaims.USERNAME, "")
                .containsEntry(ChaosJwtClaims.TENANT_ID, "");
    }

    /**
     * token 生成失败时不能先把用户的旧会话踢掉。
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldNotKickoutWhenTokenGenerationFails() {
        OAuth2TokenGenerator<OAuth2Token> tokenGenerator = mock(OAuth2TokenGenerator.class);
        when(tokenGenerator.generate(any(OAuth2TokenContext.class))).thenThrow(new IllegalStateException("签名失败"));
        AuthorizationKickoutService kickoutService = mock(AuthorizationKickoutService.class);
        ChaosGrantAuthenticationProvider provider = new ChaosGrantAuthenticationProvider(
                List.of(handlerReturning(alice())),
                new InMemoryOAuth2AuthorizationService(),
                tokenGenerator,
                kickoutService,
                event -> { });
        useAuthorizationServerContext();

        assertThatThrownBy(() -> provider.authenticate(passwordRequest())).isInstanceOf(IllegalStateException.class);

        verify(kickoutService, never()).kickout(any(), any(), any());
        verify(kickoutService, never()).kickout(any(), any(), any(), any());
    }

    /**
     * 互踢在新授权保存之后执行，并保留新授权。
     */
    @Test
    void shouldKickoutAfterSaveAndRetainNewAuthorization() {
        InMemoryOAuth2AuthorizationService authService = spy(new InMemoryOAuth2AuthorizationService());
        AuthorizationKickoutService kickoutService = mock(AuthorizationKickoutService.class);
        ChaosGrantAuthenticationProvider provider = new ChaosGrantAuthenticationProvider(
                List.of(handlerReturning(alice())), authService, accessTokenGenerator(), kickoutService, event -> { });
        useAuthorizationServerContext();

        provider.authenticate(passwordRequest());

        ArgumentCaptor<OAuth2Authorization> saved = ArgumentCaptor.forClass(OAuth2Authorization.class);
        InOrder order = inOrder(authService, kickoutService);
        order.verify(authService).save(saved.capture());
        order.verify(kickoutService).kickout(any(), any(), any(), eq(saved.getValue().getId()));
    }

    /**
     * 互踢失败时撤回刚保存的新授权，避免开启互踢后残留并存会话。
     */
    @Test
    void shouldRemoveNewAuthorizationWhenKickoutFails() {
        InMemoryOAuth2AuthorizationService authService = new InMemoryOAuth2AuthorizationService();
        AuthorizationKickoutService kickoutService = mock(AuthorizationKickoutService.class);
        doThrow(new IllegalStateException("redis down"))
                .when(kickoutService).kickout(any(), any(), any(), anyString());
        ChaosGrantAuthenticationProvider provider = new ChaosGrantAuthenticationProvider(
                List.of(handlerReturning(alice())), authService, accessTokenGenerator(), kickoutService, event -> { });
        useAuthorizationServerContext();

        assertThatThrownBy(() -> provider.authenticate(passwordRequest())).hasMessage("redis down");

        assertThat(authService.findByToken("access-1", OAuth2TokenType.ACCESS_TOKEN)).isNull();
    }

    /**
     * 不开启会话的登录方式（如个人访问令牌）不踢掉用户的其他会话，但仍登记到会话索引。
     */
    @Test
    void shouldSkipKickoutWhenHandlerDoesNotCreateSession() {
        AuthorizationKickoutService kickoutService = mock(AuthorizationKickoutService.class);
        InMemoryAuthorizationSessionRegistry sessionRegistry = new InMemoryAuthorizationSessionRegistry();
        ChaosGrantAuthenticationHandler handler = new ChaosGrantAuthenticationHandler() {
            @Override
            public AuthorizationGrantType grantType() {
                return ChaosAuthorizationGrantTypes.PASSWORD;
            }

            @Override
            public LoginUser authenticate(Map<String, Object> parameters) {
                return alice();
            }

            @Override
            public boolean createsSession() {
                return false;
            }
        };
        ChaosGrantAuthenticationProvider provider = new ChaosGrantAuthenticationProvider(
                List.of(handler), new InMemoryOAuth2AuthorizationService(), accessTokenGenerator(),
                kickoutService, sessionRegistry, event -> { });
        useAuthorizationServerContext();

        provider.authenticate(passwordRequest());

        verify(kickoutService, never()).kickout(any(), any(), any(), any());
        assertThat(sessionRegistry.findByPrincipal("1001")).hasSize(1);
    }

    /**
     * 派生的授权记下来源；换取期间来源已经退出时撤回，不能留下没人会撤销的令牌。
     */
    @Test
    void derivedAuthorizationShouldRecordItsSourceAndRequireItToBeAlive() {
        InMemoryOAuth2AuthorizationService authService = new InMemoryOAuth2AuthorizationService();
        InMemoryAuthorizationSessionRegistry sessionRegistry = new InMemoryAuthorizationSessionRegistry();
        java.util.concurrent.atomic.AtomicReference<String> source =
                new java.util.concurrent.atomic.AtomicReference<>("ended");
        ChaosGrantAuthenticationHandler handler = new ChaosGrantAuthenticationHandler() {
            @Override
            public AuthorizationGrantType grantType() {
                return ChaosAuthorizationGrantTypes.PASSWORD;
            }

            @Override
            public LoginUser authenticate(Map<String, Object> parameters) {
                return alice();
            }

            @Override
            public String parentAuthorizationId(Map<String, Object> parameters) {
                return source.get();
            }
        };
        ChaosGrantAuthenticationProvider provider = new ChaosGrantAuthenticationProvider(List.of(handler),
                authService, accessTokenGenerator(), mock(AuthorizationKickoutService.class), sessionRegistry,
                event -> { });
        useAuthorizationServerContext();

        assertThatThrownBy(() -> provider.authenticate(passwordRequest()))
                .isInstanceOf(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class);
        assertThat(sessionRegistry.findByPrincipal("1001")).isEmpty();

        source.set(null);
        provider.authenticate(passwordRequest());
        String parent = sessionRegistry.findByPrincipal("1001").iterator().next().authorizationId();
        source.set(parent);
        provider.authenticate(passwordRequest());
        assertThat(sessionRegistry.findByPrincipal("1001")).hasSize(2)
                .extracting(session -> com.chaos.authorization.session.AuthorizationSessionAttributes
                        .parentAuthorizationId(authService.findById(session.authorizationId())).orElse(""))
                .containsExactlyInAnyOrder("", parent);
    }

    /**
     * 可信客户端上报的 user_ip 作为登录 IP，其他客户端上报的忽略。
     */
    @Test
    void shouldUseUserIpOnlyFromTrustedClients() {
        List<Map<String, Object>> seen = new ArrayList<>();
        ChaosGrantAuthenticationHandler handler = new ChaosGrantAuthenticationHandler() {
            @Override
            public AuthorizationGrantType grantType() {
                return ChaosAuthorizationGrantTypes.PASSWORD;
            }

            @Override
            public LoginUser authenticate(Map<String, Object> parameters) {
                seen.add(parameters);
                return alice();
            }
        };
        List<AuditEvent> events = new ArrayList<>();
        ChaosGrantAuthenticationProvider provider = new ChaosGrantAuthenticationProvider(
                List.of(handler), new InMemoryOAuth2AuthorizationService(), accessTokenGenerator(),
                new NoopAuthorizationKickoutService(), events::add);
        useAuthorizationServerContext();
        ChaosGrantAuthenticationToken request = new ChaosGrantAuthenticationToken(
                ChaosAuthorizationGrantTypes.PASSWORD,
                (org.springframework.security.core.Authentication) passwordRequest().getPrincipal(),
                Map.of("scope", "read", "ip", "10.0.0.5", "user_ip", "203.0.113.9"));

        provider.authenticate(request);
        assertThat(seen.get(0)).containsEntry("ip", "10.0.0.5");
        assertThat(events.get(0).ip()).isEqualTo("10.0.0.5");

        provider.setUserIpTrustedClients(List.of("chaos-client"));
        provider.authenticate(request);
        assertThat(seen.get(1)).containsEntry("ip", "203.0.113.9");
        assertThat(events.get(1).ip()).isEqualTo("203.0.113.9");
    }

    private static LoginUser alice() {
        return new LoginUser("1001", "alice", "tenant-a", Set.of("user"), Set.of());
    }

    private static ChaosGrantAuthenticationHandler handlerReturning(LoginUser user) {
        return new ChaosGrantAuthenticationHandler() {
            @Override
            public AuthorizationGrantType grantType() {
                return ChaosAuthorizationGrantTypes.PASSWORD;
            }

            @Override
            public LoginUser authenticate(Map<String, Object> parameters) {
                return user;
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static OAuth2TokenGenerator<OAuth2Token> accessTokenGenerator() {
        OAuth2TokenGenerator<OAuth2Token> tokenGenerator = mock(OAuth2TokenGenerator.class);
        when(tokenGenerator.generate(any(OAuth2TokenContext.class))).thenReturn(
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-1",
                        Instant.now(), Instant.now().plusSeconds(300)));
        return tokenGenerator;
    }

    private static ChaosGrantAuthenticationToken passwordRequest() {
        RegisteredClient client = RegisteredClient.withId("client-1")
                .clientId("chaos-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientSecret("{noop}secret")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .scope("read")
                .build();
        OAuth2ClientAuthenticationToken clientPrincipal = new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "{noop}secret");
        return new ChaosGrantAuthenticationToken(
                ChaosAuthorizationGrantTypes.PASSWORD, clientPrincipal, Map.of("scope", "read"));
    }

    private static void useAuthorizationServerContext() {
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
}
