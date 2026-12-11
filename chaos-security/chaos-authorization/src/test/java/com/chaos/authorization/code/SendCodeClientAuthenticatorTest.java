package com.chaos.authorization.code;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 发码接口客户端认证测试。
 *
 * @author Michael
 * @since 4.3.0
 */
class SendCodeClientAuthenticatorTest {

    private final SendCodeClientAuthenticator authenticator = new SendCodeClientAuthenticator(
            new InMemoryRegisteredClientRepository(
                    client("tianyan", "{noop}tianyan-secret", ChaosAuthorizationGrantTypes.EMAIL_CODE,
                            ClientAuthenticationMethod.CLIENT_SECRET_BASIC, ClientAuthenticationMethod.CLIENT_SECRET_POST),
                    client("admin", "{noop}admin-secret", AuthorizationGrantType.REFRESH_TOKEN,
                            ClientAuthenticationMethod.CLIENT_SECRET_BASIC),
                    client("basic-only", "{noop}basic-secret", ChaosAuthorizationGrantTypes.EMAIL_CODE,
                            ClientAuthenticationMethod.CLIENT_SECRET_BASIC)),
            PasswordEncoderFactories.createDelegatingPasswordEncoder());

    @Test
    void shouldTreatRequestWithoutCredentialsAsAnonymous() {
        assertThat(authenticate(new MockHttpServletRequest()).status())
                .isEqualTo(SendCodeClientAuthenticator.Status.ANONYMOUS);
    }

    @Test
    void shouldAuthenticateWithHttpBasic() {
        SendCodeClientAuthenticator.Result result = authenticate(basic("tianyan", "tianyan-secret"));

        assertThat(result.status()).isEqualTo(SendCodeClientAuthenticator.Status.AUTHENTICATED);
        assertThat(result.client().getClientId()).isEqualTo("tianyan");
    }

    @Test
    void shouldAuthenticateWithFormParameters() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addParameter("client_id", "tianyan");
        request.addParameter("client_secret", "tianyan-secret");

        assertThat(authenticate(request).status()).isEqualTo(SendCodeClientAuthenticator.Status.AUTHENTICATED);
    }

    @Test
    void shouldRejectInvalidCredentials() {
        MockHttpServletRequest missingSecret = new MockHttpServletRequest();
        missingSecret.addParameter("client_id", "tianyan");
        MockHttpServletRequest postNotAllowed = new MockHttpServletRequest();
        postNotAllowed.addParameter("client_id", "basic-only");
        postNotAllowed.addParameter("client_secret", "basic-secret");
        MockHttpServletRequest malformed = new MockHttpServletRequest();
        malformed.addHeader("Authorization", "Basic not-base64!");

        assertThat(authenticate(basic("tianyan", "wrong")).status())
                .isEqualTo(SendCodeClientAuthenticator.Status.INVALID_CLIENT);
        assertThat(authenticate(basic("unknown", "secret")).status())
                .isEqualTo(SendCodeClientAuthenticator.Status.INVALID_CLIENT);
        assertThat(authenticate(missingSecret).status()).isEqualTo(SendCodeClientAuthenticator.Status.INVALID_CLIENT);
        assertThat(authenticate(postNotAllowed).status()).isEqualTo(SendCodeClientAuthenticator.Status.INVALID_CLIENT);
        assertThat(authenticate(malformed).status()).isEqualTo(SendCodeClientAuthenticator.Status.INVALID_CLIENT);
    }

    @Test
    void shouldRejectClientWithoutGrantType() {
        assertThat(authenticate(basic("admin", "admin-secret")).status())
                .isEqualTo(SendCodeClientAuthenticator.Status.UNAUTHORIZED_CLIENT);
    }

    private SendCodeClientAuthenticator.Result authenticate(MockHttpServletRequest request) {
        return authenticator.authenticate(request, ChaosAuthorizationGrantTypes.EMAIL_CODE);
    }

    private static MockHttpServletRequest basic(String clientId, String secret) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Basic " + Base64.getEncoder()
                .encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8)));
        return request;
    }

    private static RegisteredClient client(
            String clientId, String secret, AuthorizationGrantType grantType, ClientAuthenticationMethod... methods) {
        RegisteredClient.Builder builder = RegisteredClient.withId(clientId)
                .clientId(clientId)
                .clientSecret(secret)
                .authorizationGrantType(grantType);
        for (ClientAuthenticationMethod method : methods) {
            builder.clientAuthenticationMethod(method);
        }
        return builder.build();
    }
}
