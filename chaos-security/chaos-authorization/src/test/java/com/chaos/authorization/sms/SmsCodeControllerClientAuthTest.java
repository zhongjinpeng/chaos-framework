package com.chaos.authorization.sms;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.authorization.code.SendCodeClientAuthenticator;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.core.net.ForwardedClientIpResolver;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 短信发码接口的客户端认证：带凭据时按客户端发码，匿名请求由 allow-anonymous-send 决定。
 *
 * @author Michael
 * @since 4.3.0
 */
class SmsCodeControllerClientAuthTest {

    private final List<SmsCodeMessage> sent = new ArrayList<>();

    private final SmsSender recordingSender = new SmsSender() {
        @Override
        public void send(String tenant, String mobile, String code, Duration ttl) {
            throw new UnsupportedOperationException("framework calls send(SmsCodeMessage)");
        }

        @Override
        public void send(SmsCodeMessage message) {
            sent.add(message);
        }
    };

    @Test
    void shouldPassClientIdToSenderWhenAuthenticated() {
        var response = controller(true).send("13800138000", "", null, null, null, null, basic("sandbox-secret"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sent).singleElement().satisfies(message -> assertThat(message.clientId()).isEqualTo("sandbox"));
    }

    @Test
    void shouldAcceptAnonymousRequestWhenAllowed() {
        var response = controller(true).send("13800138000", "", null, null, null, null, new MockHttpServletRequest());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sent).singleElement().satisfies(message -> assertThat(message.clientId()).isNull());
    }

    @Test
    void shouldRejectAnonymousRequestWhenNotAllowed() {
        var response = controller(false).send("13800138000", "", null, null, null, null, new MockHttpServletRequest());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(sent).isEmpty();
    }

    @Test
    void shouldRejectWrongCredentialsEvenWhenAnonymousIsAllowed() {
        var response = controller(true).send("13800138000", "", null, null, null, null, basic("wrong"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).containsEntry("error", "invalid_client");
    }

    @Test
    void shouldCallLegacyFourArgumentSenderByDefault() {
        List<String> legacy = new ArrayList<>();
        SmsSender sender = (tenant, mobile, code, ttl) -> legacy.add(mobile);

        sender.send(new SmsCodeMessage("t1", "sandbox", "13800138000", "123456", Duration.ofMinutes(5)));

        assertThat(legacy).containsExactly("13800138000");
    }

    private SmsCodeController controller(boolean allowAnonymous) {
        RegisteredClient sandbox = RegisteredClient.withId("sandbox")
                .clientId("sandbox")
                .clientSecret("{noop}sandbox-secret")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(ChaosAuthorizationGrantTypes.SMS_CODE)
                .build();
        DefaultSmsCodeService service = new DefaultSmsCodeService(
                new InMemorySmsCodeStore(100), recordingSender, null, 6, Duration.ofMinutes(5), Duration.ZERO, false);
        return new SmsCodeController(service, new ForwardedClientIpResolver(),
                new SendCodeClientAuthenticator(new InMemoryRegisteredClientRepository(sandbox),
                        PasswordEncoderFactories.createDelegatingPasswordEncoder()),
                allowAnonymous);
    }

    private static MockHttpServletRequest basic(String secret) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Basic " + Base64.getEncoder()
                .encodeToString(("sandbox:" + secret).getBytes(StandardCharsets.UTF_8)));
        return request;
    }
}
