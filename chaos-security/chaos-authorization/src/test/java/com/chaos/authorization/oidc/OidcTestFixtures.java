package com.chaos.authorization.oidc;

import com.chaos.authorization.grant.LoginUserAuthenticationToken;
import com.chaos.security.api.auth.LoginUser;
import java.security.Principal;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;

/**
 * OIDC 相关测试共用的客户端与授权对象。
 */
final class OidcTestFixtures {

    static final LoginUser ALICE = new LoginUser("1001", "alice", "tenant-a", Set.of("user"), Set.of("order:read"));

    private OidcTestFixtures() {
    }

    static RegisteredClient client(String clientId, String backchannelLogoutUri, String... scopes) {
        ClientSettings.Builder settings = ClientSettings.builder();
        if (backchannelLogoutUri != null) {
            settings.setting(ClientOidcSettings.BACKCHANNEL_LOGOUT_URI, backchannelLogoutUri);
        }
        RegisteredClient.Builder builder = RegisteredClient.withId("id-" + clientId)
                .clientId(clientId)
                .clientSecret("{noop}secret-" + clientId)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("https://app.example.com/callback")
                .clientSettings(settings.build());
        for (String scope : scopes) {
            builder.scope(scope);
        }
        return builder.build();
    }

    static OAuth2Authorization authorization(
            RegisteredClient client, String id, String accessTokenValue, Instant expiresAt, boolean withIdToken) {
        Instant issuedAt = expiresAt.minusSeconds(600);
        OAuth2Authorization.Builder builder = OAuth2Authorization.withRegisteredClient(client)
                .id(id)
                .principalName(ALICE.userId())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizedScopes(client.getScopes())
                .attribute(Principal.class.getName(), new LoginUserAuthenticationToken(ALICE))
                .accessToken(new OAuth2AccessToken(
                        OAuth2AccessToken.TokenType.BEARER, accessTokenValue, issuedAt, expiresAt, client.getScopes()));
        if (withIdToken) {
            Map<String, Object> claims = Map.of("sub", ALICE.userId(), "iss", "https://auth.example.com");
            builder.token(new OidcIdToken("id-token-" + id, issuedAt, expiresAt, claims),
                    metadata -> metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claims));
        }
        return builder.build();
    }
}
