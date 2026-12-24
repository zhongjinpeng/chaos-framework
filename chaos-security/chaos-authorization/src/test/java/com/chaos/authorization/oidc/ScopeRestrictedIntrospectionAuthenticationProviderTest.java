package com.chaos.authorization.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

class ScopeRestrictedIntrospectionAuthenticationProviderTest {

    private final AuthenticationProvider delegate = mock(AuthenticationProvider.class);

    private final ScopeRestrictedIntrospectionAuthenticationProvider provider =
            new ScopeRestrictedIntrospectionAuthenticationProvider(delegate, "introspect");

    @Test
    void shouldRejectClientWithoutRequiredScope() {
        assertThatThrownBy(() -> provider.authenticate(request(OidcTestFixtures.client("web", null, "read"))))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex ->
                        assertThat(ex.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.INSUFFICIENT_SCOPE));

        verify(delegate, never()).authenticate(any());
    }

    @Test
    void shouldDelegateWhenClientHasRequiredScope() {
        Authentication request = request(OidcTestFixtures.client("gateway", null, "introspect"));
        when(delegate.authenticate(request)).thenReturn(request);

        assertThat(provider.authenticate(request)).isSameAs(request);
    }

    @Test
    void shouldRequireNonBlankScope() {
        assertThatThrownBy(() -> new ScopeRestrictedIntrospectionAuthenticationProvider(delegate, " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Authentication request(RegisteredClient client) {
        OAuth2ClientAuthenticationToken principal = new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "{noop}secret");
        return new OAuth2TokenIntrospectionAuthenticationToken("some-token", principal, null, Map.of());
    }
}
