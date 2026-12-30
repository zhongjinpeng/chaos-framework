package com.chaos.authorization.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.code.ClientCodeSettings;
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
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;

/**
 * 邮箱发码接口：必须认证客户端，按客户端配置发码。
 *
 * @author Michael
 * @since 4.3.0
 */
class EmailCodeControllerTest {

    private final List<EmailCodeMessage> sent = new ArrayList<>();

    private final CaptchaService captchaService = mock(CaptchaService.class);

    private final EmailCodeController controller;

    EmailCodeControllerTest() {
        RegisteredClient sandbox = client("sandbox", ChaosAuthorizationGrantTypes.EMAIL_CODE, ClientSettings.builder()
                .setting(ClientCodeSettings.EMAIL_REQUIRE_CAPTCHA, false)
                .setting(ClientCodeSettings.EMAIL_SUBJECT, "【示例商城】登录验证码")
                .build());
        RegisteredClient defaultPolicy = client("default-policy", ChaosAuthorizationGrantTypes.EMAIL_CODE,
                ClientSettings.builder().build());
        RegisteredClient admin = client("admin", AuthorizationGrantType.REFRESH_TOKEN, ClientSettings.builder().build());
        DefaultEmailCodeService service = new DefaultEmailCodeService(
                new InMemoryEmailCodeStore(100), sent::add, captchaService, 6, Duration.ofMinutes(5), Duration.ZERO,
                true, null);
        controller = new EmailCodeController(service, new ForwardedClientIpResolver(),
                new SendCodeClientAuthenticator(new InMemoryRegisteredClientRepository(sandbox, defaultPolicy, admin),
                        PasswordEncoderFactories.createDelegatingPasswordEncoder()));
    }

    @Test
    void disabledTenantShouldNotReceiveMail() {
        controller.setSendPolicy((client, tenant) -> !"t1".equals(tenant));
        var result = controller.send("a@example.com", null, "t1", null, null, null, basic("sandbox"));
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sent).isEmpty();
    }

    @Test
    void shouldRejectAnonymousRequest() {
        var response = controller.send("a@example.com", "", null, null, null, null, new MockHttpServletRequest());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).containsEntry("error", "invalid_client");
        assertThat(response.getHeaders().getFirst("WWW-Authenticate")).startsWith("Basic");
        assertThat(sent).isEmpty();
    }

    @Test
    void shouldRejectClientWithoutEmailCodeGrant() {
        var response = controller.send("a@example.com", "", null, null, null, null, basic("admin"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).containsEntry("error", "unauthorized_client");
    }

    @Test
    void shouldApplyClientSettings() {
        var sandbox = controller.send("a@example.com", "t1", null, null, null, "203.0.113.9", basic("sandbox"));
        var defaultPolicy = controller.send("b@example.com", "t1", null, null, null, null, basic("default-policy"));

        assertThat(sandbox.getStatusCode()).as("示例商城关闭了图形验证码").isEqualTo(HttpStatus.OK);
        assertThat(defaultPolicy.getStatusCode()).as("未单独配置的客户端沿用全局 require-captcha=true").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(defaultPolicy.getBody()).containsEntry("error", "invalid_captcha");
        assertThat(sent).singleElement().satisfies(message -> {
            assertThat(message.clientId()).isEqualTo("sandbox");
            assertThat(message.tenant()).isEqualTo("t1");
            assertThat(message.subject()).isEqualTo("【示例商城】登录验证码");
            assertThat(message.from()).isNull();
        });
    }

    private static MockHttpServletRequest basic(String clientId) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Basic " + Base64.getEncoder()
                .encodeToString((clientId + ":" + clientId + "-secret").getBytes(StandardCharsets.UTF_8)));
        return request;
    }

    private static RegisteredClient client(String clientId, AuthorizationGrantType grantType, ClientSettings settings) {
        return RegisteredClient.withId(clientId)
                .clientId(clientId)
                .clientSecret("{noop}" + clientId + "-secret")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(grantType)
                .clientSettings(settings)
                .build();
    }
}
