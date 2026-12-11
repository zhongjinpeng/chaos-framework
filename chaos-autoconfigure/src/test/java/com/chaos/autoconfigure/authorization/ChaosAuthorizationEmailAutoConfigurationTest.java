package com.chaos.autoconfigure.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.code.ClientCodeSettings;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.email.DefaultEmailCodeService;
import com.chaos.authorization.email.EmailCodeController;
import com.chaos.authorization.email.EmailCodeMessage;
import com.chaos.authorization.email.EmailCodeGrantAuthenticationHandler;
import com.chaos.authorization.email.EmailCodeStore;
import com.chaos.authorization.email.EmailSender;
import com.chaos.authorization.email.InMemoryEmailCodeStore;
import com.chaos.authorization.email.MailEmailSender;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.security.api.auth.LoginUser;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.mail.MailSender;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

/**
 * 邮箱验证码登录的自动装配测试：与 password 一样默认注册，由客户端 grant-types 决定能否使用；
 * 只有客户端声明 email_code 或开启发码接口时才检查前置条件。
 *
 * @author Michael
 * @since 4.3.0
 */
class ChaosAuthorizationEmailAutoConfigurationTest {

    private static final LoginUser USER = new LoginUser("1", "alice", "t", Set.of(), Set.of());

    private static final String EMAIL_CLIENT = "chaos.authorization.client.registrations.web.grant-types=password,email_code";

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosAuthorizationAutoConfiguration.class))
            .withPropertyValues(
                    "chaos.authorization.client.registrations.web.secret={noop}web-secret")
            .withBean("authorizationServerSecurityFilterChain", Object.class, Object::new)
            .withBean("authorizationServerDefaultSecurityFilterChain", Object.class, Object::new);

    @Test
    void shouldRegisterEmailLoginLikePasswordWithoutExtraSwitches() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(EmailCodeGrantAuthenticationHandler.class);
            assertThat(context).hasSingleBean(DefaultEmailCodeService.class);
            assertThat(context.getBean(EmailCodeStore.class)).isInstanceOf(InMemoryEmailCodeStore.class);
            assertThat(context).as("发码接口与登录一起默认注册，由客户端认证与 grant-types 决定谁能调用")
                    .hasSingleBean(EmailCodeController.class);
        });
    }

    @Test
    void shouldNotRegisterHandlerWhenExplicitlyDisabled() {
        contextRunner
                .withPropertyValues("chaos.authorization.grant.default-email-enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(EmailCodeGrantAuthenticationHandler.class));
    }

    @Test
    void shouldStartWhenClientDeclaresEmailCodeAndUserServiceSupportsIt() {
        contextRunner
                .withBean(ChaosAuthorizationUserService.class, EmailUserService::new)
                .withBean(EmailSender.class, () -> message -> { })
                .withBean(CaptchaService.class, () -> mock(CaptchaService.class))
                .withPropertyValues(EMAIL_CLIENT)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(EmailCodeController.class);
                    assertThat(ChaosAuthorizationAutoConfiguration.resolveDefaultChainPermitPaths(
                            context.getBean(ChaosAuthorizationProperties.class)))
                            .contains("/api/v1/auth/email/send");
                });
    }

    @Test
    void shouldFailWhenClientDeclaresEmailCodeButUserServiceDoesNotImplementLoadByEmail() {
        contextRunner
                .withBean(ChaosAuthorizationUserService.class, MobileOnlyUserService::new)
                .withBean(EmailSender.class, () -> message -> { })
                .withPropertyValues(EMAIL_CLIENT, "chaos.authorization.email.require-captcha=false")
                .run(context -> assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(ChaosDiagnosticException.class)
                        .rootCause().hasMessageContaining("loadByEmail"));
    }

    @Test
    void shouldIgnoreMissingLoadByEmailWhenNoClientDeclaresEmailCode() {
        contextRunner
                .withBean(ChaosAuthorizationUserService.class, MobileOnlyUserService::new)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void shouldUseSpringMailSenderWhenPresent() {
        contextRunner
                .withBean(MailSender.class, () -> mock(MailSender.class))
                .run(context -> assertThat(context.getBean(EmailSender.class)).isInstanceOf(MailEmailSender.class));
    }

    @Test
    void shouldDefaultSenderAddressToSmtpUsername() {
        MailSender mailSender = mock(MailSender.class);
        contextRunner
                .withBean(MailSender.class, () -> mailSender)
                .withPropertyValues("spring.mail.username=noreply@example.com")
                .run(context -> {
                    context.getBean(EmailSender.class).send(new EmailCodeMessage(
                            "", "web", "a@example.com", "123456", java.time.Duration.ofMinutes(5), null, null, null));
                    org.mockito.ArgumentCaptor<org.springframework.mail.SimpleMailMessage> captor =
                            org.mockito.ArgumentCaptor.forClass(org.springframework.mail.SimpleMailMessage.class);
                    org.mockito.Mockito.verify(mailSender).send(captor.capture());
                    assertThat(captor.getValue().getFrom()).isEqualTo("noreply@example.com");
                });
    }

    @Test
    void shouldFailWhenClientDeclaresEmailCodeAndCaptchaIsRequiredButDisabled() {
        contextRunner
                .withBean(ChaosAuthorizationUserService.class, EmailUserService::new)
                .withBean(EmailSender.class, () -> message -> { })
                .withPropertyValues(EMAIL_CLIENT)
                .run(context -> assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(ChaosDiagnosticException.class)
                        .rootCause().hasMessageContaining("CaptchaService"));
    }

    @Test
    void shouldNotRequireCaptchaWhenEveryDeclaringClientDisablesIt() {
        contextRunner
                .withBean(ChaosAuthorizationUserService.class, EmailUserService::new)
                .withBean(EmailSender.class, () -> message -> { })
                .withPropertyValues(EMAIL_CLIENT,
                        "chaos.authorization.client.registrations.web.email.require-captcha=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(EmailCodeController.class);
                });
    }

    @Test
    void shouldStoreClientEmailSettingsInRegisteredClient() {
        contextRunner
                .withBean(ChaosAuthorizationUserService.class, EmailUserService::new)
                .withBean(EmailSender.class, () -> message -> { })
                .withPropertyValues(EMAIL_CLIENT,
                        "chaos.authorization.client.registrations.web.email.require-captcha=false",
                        "chaos.authorization.client.registrations.web.email.subject=【天眼】登录验证码",
                        "chaos.authorization.client.registrations.web.sms.require-captcha=true")
                .run(context -> {
                    RegisteredClient client = context.getBean(RegisteredClientRepository.class).findByClientId("web");
                    assertThat(ClientCodeSettings.bool(client, ClientCodeSettings.EMAIL_REQUIRE_CAPTCHA, true)).isFalse();
                    assertThat(ClientCodeSettings.text(client, ClientCodeSettings.EMAIL_SUBJECT, null))
                            .isEqualTo("【天眼】登录验证码");
                    assertThat(ClientCodeSettings.text(client, ClientCodeSettings.EMAIL_FROM, "default"))
                            .isEqualTo("default");
                    assertThat(ClientCodeSettings.bool(client, ClientCodeSettings.SMS_REQUIRE_CAPTCHA, false)).isTrue();
                });
    }

    @Test
    void shouldFailWhenClientDeclaresEmailCodeWithoutSender() {
        contextRunner
                .withBean(ChaosAuthorizationUserService.class, EmailUserService::new)
                .withPropertyValues(EMAIL_CLIENT, "chaos.authorization.email.require-captcha=false")
                .run(context -> assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(ChaosDiagnosticException.class)
                        .rootCause().hasMessageContaining("EmailSender"));
    }

    @Test
    void shouldRejectInMemoryStoreInProductionOnlyWhenEmailIsUsed() {
        WebApplicationContextRunner production = contextRunner
                .withBean(ChaosAuthorizationUserService.class, EmailUserService::new)
                .withBean(EmailSender.class, () -> message -> { })
                .withPropertyValues("chaos.production-safety.production-mode=true",
                        "chaos.authorization.email.require-captcha=false");

        production.run(context -> assertThat(context).hasNotFailed());
        production.withPropertyValues(EMAIL_CLIENT)
                .run(context -> assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(ChaosDiagnosticException.class)
                        .rootCause().hasMessageContaining("InMemoryEmailCodeStore"));
        production.withPropertyValues(EMAIL_CLIENT,
                        "chaos.production-safety.allowed-unsafe-defaults=in-memory-email-code-store")
                .run(context -> assertThat(context).hasNotFailed());
    }

    static class MobileOnlyUserService implements ChaosAuthorizationUserService {

        @Override
        public LoginUser authenticateByUsername(String username, String password) {
            return USER;
        }

        @Override
        public LoginUser loadByMobile(String mobile) {
            return USER;
        }
    }

    static class EmailUserService extends MobileOnlyUserService {

        @Override
        public LoginUser loadByEmail(String tenant, String email) {
            return USER;
        }
    }
}
