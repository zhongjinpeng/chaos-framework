package com.chaos.authorization.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

class AuthorizationSessionAttributesTest {

    private final RegisteredClient client = RegisteredClient.withId("client-1")
            .clientId("chaos-client")
            .clientSecret("{noop}secret")
            .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
            .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
            .build();

    /**
     * 数值属性经 Redis / JDBC 存取后可能变成 Integer 或字符串。
     */
    @Test
    void shouldReadNumericAttributesRegardlessOfStoredType() {
        OAuth2Authorization authorization = builder()
                .attribute(AuthorizationSessionAttributes.SESSION_STARTED_AT, "1700000000000")
                .attribute(AuthorizationSessionAttributes.AUTH_TIME, 1_700_000_000)
                .attribute(AuthorizationSessionAttributes.SSO_SESSION_ID, "sid-1")
                .build();

        assertThat(AuthorizationSessionAttributes.sessionStartedAt(authorization))
                .contains(Instant.ofEpochMilli(1_700_000_000_000L));
        assertThat(AuthorizationSessionAttributes.authTime(authorization))
                .contains(Instant.ofEpochSecond(1_700_000_000L));
        assertThat(AuthorizationSessionAttributes.ssoSessionId(authorization)).contains("sid-1");
    }

    @Test
    void shouldReturnEmptyForMissingOrMalformedAttributes() {
        OAuth2Authorization authorization = builder()
                .attribute(AuthorizationSessionAttributes.SESSION_STARTED_AT, "yesterday")
                .attribute(AuthorizationSessionAttributes.SSO_SESSION_ID, " ")
                .build();

        assertThat(AuthorizationSessionAttributes.sessionStartedAt(authorization)).isEmpty();
        assertThat(AuthorizationSessionAttributes.authTime(authorization)).isEmpty();
        assertThat(AuthorizationSessionAttributes.ssoSessionId(authorization)).isEmpty();
        assertThat(AuthorizationSessionAttributes.sessionStartedAt(null)).isEmpty();
    }

    private OAuth2Authorization.Builder builder() {
        return OAuth2Authorization.withRegisteredClient(client)
                .principalName("1001")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS);
    }
}
