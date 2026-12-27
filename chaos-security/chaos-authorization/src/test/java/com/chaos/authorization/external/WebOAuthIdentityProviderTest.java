package com.chaos.authorization.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;

class WebOAuthIdentityProviderTest {
    private final HttpIdentityClient http = mock(HttpIdentityClient.class);

    private WebOAuthIdentityProvider provider(ExternalLoginProperties.Type type) {
        var config = new ExternalLoginProperties.Provider();
        config.setType(type);
        config.setClientId("app");
        config.setClientSecret("secret");
        config.setTenant("acme");
        config.setRedirectUri(URI.create("https://console.example/login"));
        return new WebOAuthIdentityProvider("corp", config, http);
    }

    @Test
    void wechatRequiresSuccessfulCodeExchange() {
        var provider = provider(ExternalLoginProperties.Type.WECHAT);
        when(http.get(any(), any())).thenReturn(
                new HttpIdentityClient.Response(200, Map.of("openid", "wx", "access_token", "token")),
                new HttpIdentityClient.Response(200, Map.of("errcode", 40029, "openid", "wx")));
        assertThat(provider.authenticate(Map.of("code", "a")).subject()).isEqualTo("wx");
        assertThatThrownBy(() -> provider.authenticate(Map.of("code", "b")))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void feishuResolvesOpenIdUsingTheReturnedUserToken() {
        var provider = provider(ExternalLoginProperties.Type.FEISHU);
        when(http.post(any(), any())).thenReturn(
                new HttpIdentityClient.Response(200, Map.of("access_token", "token", "code", 0)),
                new HttpIdentityClient.Response(400, Map.of("error", "invalid_grant")));
        when(http.get(any(), eq(Map.of("Authorization", "Bearer token")))).thenReturn(
                new HttpIdentityClient.Response(200, Map.of("code", 0, "data", Map.of("open_id", "ou_id"))));
        assertThat(provider.authenticate(Map.of("code", "a")).subject()).isEqualTo("ou_id");
        assertThatThrownBy(() -> provider.authenticate(Map.of("code", "b")))
                .isInstanceOf(BadCredentialsException.class);
    }
}
