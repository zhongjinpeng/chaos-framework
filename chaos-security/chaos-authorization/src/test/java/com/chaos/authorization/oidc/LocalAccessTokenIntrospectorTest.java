package com.chaos.authorization.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;

class LocalAccessTokenIntrospectorTest {

    private final RegisteredClient client = OidcTestFixtures.client("app", null, "openid", "profile");

    private final InMemoryOAuth2AuthorizationService authorizationService = new InMemoryOAuth2AuthorizationService();

    private final LocalAccessTokenIntrospector introspector = new LocalAccessTokenIntrospector(authorizationService);

    @Test
    void shouldAcceptActiveAccessToken() {
        authorizationService.save(OidcTestFixtures.authorization(
                client, "a-1", "access-1", Instant.now().plusSeconds(300), true));

        OAuth2AuthenticatedPrincipal principal = introspector.introspect("access-1");

        assertThat(principal.getName()).isEqualTo("1001");
        assertThat(principal.getAuthorities()).extracting(Object::toString)
                .containsExactlyInAnyOrder("SCOPE_openid", "SCOPE_profile");
    }

    @Test
    void shouldRejectUnknownOrExpiredToken() {
        authorizationService.save(OidcTestFixtures.authorization(
                client, "a-2", "expired-1", Instant.now().minusSeconds(60), true));

        assertThatThrownBy(() -> introspector.introspect("missing")).isInstanceOf(BadOpaqueTokenException.class);
        assertThatThrownBy(() -> introspector.introspect("expired-1")).isInstanceOf(BadOpaqueTokenException.class);
        assertThatThrownBy(() -> introspector.introspect(" ")).isInstanceOf(BadOpaqueTokenException.class);
    }
}
