package com.chaos.authorization.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chaos.authorization.session.AuthorizationSessionAttributes;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

class AuthorizationEndpointSessionBindingProviderTest {

    @Test
    void shouldBindSsoSessionToIssuedAuthorizationCode() throws Exception {
        RegisteredClient client = OidcTestFixtures.client("app", null, "openid");
        InMemoryOAuth2AuthorizationService authorizationService = new InMemoryOAuth2AuthorizationService();
        Instant now = Instant.now();
        OAuth2AuthorizationCode code = new OAuth2AuthorizationCode("code-1", now, now.plusSeconds(300));
        authorizationService.save(OAuth2Authorization.from(OidcTestFixtures.authorization(
                client, "a-1", "access-1", now.plusSeconds(300), false)).token(code).build());
        TestingAuthenticationToken user = new TestingAuthenticationToken("1001", "n/a", "ROLE_user");
        OAuth2AuthorizationCodeRequestAuthenticationToken issued = new OAuth2AuthorizationCodeRequestAuthenticationToken(
                "https://auth.example.com/oauth2/authorize", "app", user, code,
                "https://app.example.com/callback", "state-1", Set.of("openid"));
        AuthenticationProvider delegate = mock(AuthenticationProvider.class);
        when(delegate.authenticate(issued)).thenReturn(issued);
        AuthorizationEndpointSessionBindingProvider provider =
                new AuthorizationEndpointSessionBindingProvider(delegate, authorizationService);
        Instant authenticatedAt = now.minusSeconds(120);
        AuthorizationEndpointPrincipalFilter filter = new AuthorizationEndpointPrincipalFilter(
                (request, endpoint) -> Optional.of(
                        new AuthorizationEndpointPrincipal(OidcTestFixtures.ALICE, "sid-1", authenticatedAt)),
                "/oauth2/authorize", "/connect/logout");

        try {
            filter.doFilter(new MockHttpServletRequest("GET", "/oauth2/authorize"), new MockHttpServletResponse(),
                    (request, response) -> provider.authenticate(issued));
        } finally {
            SecurityContextHolder.clearContext();
        }

        OAuth2Authorization saved =
                authorizationService.findByToken("code-1", new OAuth2TokenType(OAuth2ParameterNames.CODE));
        assertThat(AuthorizationSessionAttributes.ssoSessionId(saved)).contains("sid-1");
        assertThat(AuthorizationSessionAttributes.authTime(saved))
                .contains(Instant.ofEpochSecond(authenticatedAt.getEpochSecond()));
    }
}
