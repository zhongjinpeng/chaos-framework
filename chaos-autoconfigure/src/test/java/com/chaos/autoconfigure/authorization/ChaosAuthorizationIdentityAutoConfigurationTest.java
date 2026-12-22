package com.chaos.autoconfigure.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.external.ExternalGrantAuthenticationHandler;
import com.chaos.authorization.external.ExternalIdentity;
import com.chaos.authorization.external.ExternalIdentityProvider;
import com.chaos.authorization.mfa.MfaLoginGate;
import com.chaos.authorization.mfa.SecondFactor;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.security.api.auth.LoginUser;
import jakarta.servlet.Filter;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 经过真实的授权服务器过滤器链验证两步验证与外部登录。
 */
class ChaosAuthorizationIdentityAutoConfigurationTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosAuthorizationIdentityAutoConfiguration.class,
                    ChaosAuthorizationAutoConfiguration.class))
            .withUserConfiguration(WebSecurity.class)
            .withBean(ChaosAuthorizationUserService.class, Users::new)
            .withPropertyValues("chaos.authorization.client.registrations.web.secret={noop}s-web",
                    "chaos.authorization.client.registrations.web.grant-types=password,external,refresh_token",
                    "chaos.authorization.client.registrations.other.secret={noop}s-other",
                    "chaos.authorization.client.registrations.other.grant-types=password");

    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class WebSecurity {
    }

    @Test
    void passwordLoginShouldStayUnchangedByDefault() {
        contextRunner.run(context -> {
            assertThat(context).doesNotHaveBean(MfaLoginGate.class);
            assertThat(token(context, "web", "grant_type", "password", "username", "alice", "password", "p")
                    .path("access_token").asString()).isNotEmpty();
            assertThat(token(context, "web", "grant_type", "mfa", "mfa_token", "x", "code", "1").path("error")
                    .asString()).isNotEmpty();
        });
    }

    @Test
    void secondFactorShouldBeRequiredBeforeTokenIsIssued() {
        contextRunner.withPropertyValues("chaos.authorization.mfa.enabled=true")
                .withBean(SecondFactor.class, PinFactor::new)
                .run(context -> {
                    JsonNode first = token(context, "web", "grant_type", "password", "username", "alice",
                            "password", "p");
                    assertThat(first.path("error").asString()).isEqualTo("mfa_required");
                    assertThat(first.has("access_token")).isFalse();
                    assertThat(first.path("mfa_methods").get(0).asString()).isEqualTo("pin");
                    assertThat(first.path("expires_in").asInt()).isEqualTo(300);
                    String mfaToken = first.path("mfa_token").asString();

                    assertThat(token(context, "other", "grant_type", "mfa", "mfa_token", mfaToken, "mfa_method",
                            "pin", "code", "1234").path("error").asString()).isEqualTo("invalid_grant");
                    assertThat(token(context, "web", "grant_type", "mfa", "mfa_token", mfaToken, "mfa_method",
                            "pin", "code", "0000").path("error").asString()).isEqualTo("invalid_grant");
                    JsonNode second = token(context, "web", "grant_type", "mfa", "mfa_token", mfaToken,
                            "mfa_method", "pin", "code", "1234");
                    assertThat(second.path("access_token").asString()).isNotEmpty();
                    assertThat(second.path("refresh_token").asString()).isNotEmpty();
                    assertThat(token(context, "web", "grant_type", "mfa", "mfa_token", mfaToken, "mfa_method",
                            "pin", "code", "1234").path("error").asString()).isEqualTo("invalid_grant");

                    // 没有绑定第二因子的用户不受影响
                    assertThat(token(context, "web", "grant_type", "password", "username", "bob", "password", "p")
                            .path("access_token").asString()).isNotEmpty();
                });
    }

    @Test
    void externalLoginShouldAlsoRequireSecondFactorAndClientGrant() {
        contextRunner.withPropertyValues("chaos.authorization.mfa.enabled=true")
                .withBean(SecondFactor.class, PinFactor::new)
                .withBean(ExternalIdentityProvider.class, CodeProvider::new)
                .run(context -> {
                    assertThat(token(context, "web", "grant_type", "external", "provider", "corp", "code", "alice")
                            .path("error").asString()).isEqualTo("mfa_required");
                    assertThat(token(context, "web", "grant_type", "external", "provider", "corp", "code", "bob")
                            .path("access_token").asString()).isNotEmpty();
                    assertThat(token(context, "other", "grant_type", "external", "provider", "corp", "code", "bob")
                            .path("error").asString()).isEqualTo("unauthorized_client");
                });
    }

    @Test
    void disabledUserShouldNotRefresh() {
        AtomicBoolean disabled = new AtomicBoolean();
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosAuthorizationAutoConfiguration.class))
                .withUserConfiguration(WebSecurity.class)
                .withBean(ChaosAuthorizationUserService.class, () -> new Users() {
                    @Override
                    public Optional<LoginUser> loadByUserId(String tenantId, String userId) {
                        if (disabled.get()) {
                            throw new BadCredentialsException("disabled");
                        }
                        return Optional.empty();
                    }
                })
                .withPropertyValues("chaos.authorization.client.registrations.web.secret={noop}s-web",
                        "chaos.authorization.client.registrations.web.grant-types=password,refresh_token")
                .run(context -> {
                    JsonNode login = token(context, "web", "grant_type", "password", "username", "bob",
                            "password", "p");
                    JsonNode refreshed = token(context, "web", "grant_type", "refresh_token", "refresh_token",
                            login.path("refresh_token").asString());
                    assertThat(refreshed.path("access_token").asString()).isNotEmpty();
                    disabled.set(true);
                    assertThat(token(context, "web", "grant_type", "refresh_token", "refresh_token",
                            refreshed.path("refresh_token").asString()).path("error").asString())
                            .isEqualTo("invalid_grant");
                });
    }

    @Test
    void misconfigurationShouldFailAtStartup() {
        contextRunner.withPropertyValues("chaos.authorization.mfa.enabled=true")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "TotpSecretSource"));
        contextRunner.withPropertyValues("chaos.authorization.external.providers.ad.type=ldap")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "ldap://"));
        contextRunner.withPropertyValues("chaos.authorization.external.providers.wx.type=wecom")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "corpId"));
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosAuthorizationIdentityAutoConfiguration.class))
                .withBean(ChaosAuthorizationUserService.class, PasswordOnlyUsers::new)
                .withBean(ExternalIdentityProvider.class, CodeProvider::new)
                .run(context -> assertDiagnostic(context.getStartupFailure(), "loadByExternalIdentity"));
    }

    @Test
    void configuredProvidersShouldBeCreated() {
        contextRunner.withPropertyValues(
                        "chaos.authorization.external.providers.ad.type=ldap",
                        "chaos.authorization.external.providers.ad.ldap.url=ldaps://ad.example.com",
                        "chaos.authorization.external.providers.wx.type=wecom",
                        "chaos.authorization.external.providers.wx.client-id=c",
                        "chaos.authorization.external.providers.wx.client-secret=s",
                        "chaos.authorization.external.providers.ding.type=dingtalk",
                        "chaos.authorization.external.providers.ding.client-id=c",
                        "chaos.authorization.external.providers.ding.client-secret=s")
                .run(context -> assertThat(context).hasSingleBean(ExternalGrantAuthenticationHandler.class));
    }

    private static JsonNode token(ApplicationContext context, String client, String... parameters) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/oauth2/token");
        request.setServletPath("/oauth2/token");
        request.addHeader("Authorization", "Basic " + java.util.Base64.getEncoder()
                .encodeToString((client + ":s-" + client).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        for (int i = 0; i < parameters.length; i += 2) {
            request.addParameter(parameters[i], parameters[i + 1]);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        context.getBean("springSecurityFilterChain", Filter.class).doFilter(request, response, new MockFilterChain());
        return JsonMapper.builder().build().readTree(response.getContentAsString());
    }

    private static void assertDiagnostic(Throwable failure, String text) {
        Throwable current = failure;
        while (current != null && !(current instanceof ChaosDiagnosticException)) {
            current = current.getCause();
        }
        assertThat(current).as("startup failure: %s", failure).isNotNull();
        assertThat(((ChaosDiagnosticException) current).getDiagnostic().format()).contains(text);
    }

    private static class PasswordOnlyUsers implements ChaosAuthorizationUserService {

        @Override
        public LoginUser authenticateByUsername(String username, String password) {
            return new LoginUser(username, username, "t1", Set.of(), Set.of());
        }

        @Override
        public LoginUser loadByMobile(String mobile) {
            return authenticateByUsername(mobile, "");
        }
    }

    private static class Users extends PasswordOnlyUsers {

        @Override
        public LoginUser loadByExternalIdentity(String tenant, ExternalIdentity identity) {
            return authenticateByUsername(identity.subject(), "");
        }
    }

    private static final class PinFactor implements SecondFactor {

        @Override
        public String method() {
            return "pin";
        }

        @Override
        public boolean isEnrolled(LoginUser user) {
            return user.userId().equals("alice");
        }

        @Override
        public boolean verify(LoginUser user, String code) {
            return code.equals("1234");
        }
    }

    private static final class CodeProvider implements ExternalIdentityProvider {

        @Override
        public String name() {
            return "corp";
        }

        @Override
        public ExternalIdentity authenticate(Map<String, Object> parameters) {
            return new ExternalIdentity("corp", parameters.get("code").toString(), null, null, null, null);
        }
    }
}
