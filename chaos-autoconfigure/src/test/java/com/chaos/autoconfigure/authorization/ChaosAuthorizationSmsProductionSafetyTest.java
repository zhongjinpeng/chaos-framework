package com.chaos.autoconfigure.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.authorization.sms.DefaultSmsCodeService;
import com.chaos.authorization.sms.InMemorySmsCodeStore;
import com.chaos.authorization.sms.SmsCodeVerifier;
import com.chaos.authorization.sms.SmsSender;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

/**
 * 短信验证码：与 password 一样始终注册；短信实际在用（客户端声明 sms_code、开启发码接口或注册 SmsSender）时，
 * 生产模式拒绝内存存储，未使用短信的授权服务器不受影响。
 *
 * @author Michael
 * @since 4.3.0
 */
class ChaosAuthorizationSmsProductionSafetyTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosAuthorizationAutoConfiguration.class))
            .withPropertyValues(
                    "chaos.authorization.client.registrations.management.secret={noop}management-secret",
                    "chaos.production-safety.production-mode=true")
            .withBean("authorizationServerSecurityFilterChain", Object.class, Object::new)
            .withBean("authorizationServerDefaultSecurityFilterChain", Object.class, Object::new);

    @Test
    void shouldAlwaysRegisterSmsServiceButIgnoreInMemoryStoreWhenSmsIsNotUsed() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SmsCodeVerifier.class)).isInstanceOf(DefaultSmsCodeService.class);
        });
    }

    @Test
    void shouldRejectInMemoryStoreWhenClientDeclaresSmsCode() {
        contextRunner
                .withPropertyValues(
                        "chaos.authorization.client.registrations.management.grant-types=password,sms_code")
                .run(context -> assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(ChaosDiagnosticException.class)
                        .rootCause().hasMessageContaining("InMemorySmsCodeStore"));
    }

    @Test
    void shouldRejectInMemoryStoreWhenSmsSenderIsRegistered() {
        contextRunner
                .withBean(SmsSender.class, () -> (tenant, mobile, code, ttl) -> { })
                .run(context -> assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(ChaosDiagnosticException.class)
                        .rootCause().hasMessageContaining("InMemorySmsCodeStore"));
    }

    @Test
    void shouldAllowInMemoryStoreWhenExplicitlyAllowed() {
        contextRunner
                .withBean(SmsSender.class, () -> (tenant, mobile, code, ttl) -> { })
                .withPropertyValues("chaos.production-safety.allowed-unsafe-defaults=in-memory-sms-code-store")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(InMemorySmsCodeStore.class);
                });
    }

    @Test
    void shouldOnlyWarnWhenFailFastDisabled() {
        contextRunner
                .withBean(SmsSender.class, () -> (tenant, mobile, code, ttl) -> { })
                .withPropertyValues("chaos.production-safety.fail-fast=false")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void shouldFailWhenSendEndpointHasNoSmsSender() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosAuthorizationAutoConfiguration.class))
                .withPropertyValues(
                        "chaos.authorization.client.registrations.management.secret={noop}management-secret",
                        "chaos.authorization.sms.send-endpoint-enabled=true")
                .withBean("authorizationServerSecurityFilterChain", Object.class, Object::new)
                .withBean("authorizationServerDefaultSecurityFilterChain", Object.class, Object::new)
                .run(context -> assertThat(context).getFailure()
                        .hasRootCauseInstanceOf(ChaosDiagnosticException.class)
                        .rootCause().hasMessageContaining("SmsSender"));
    }
}
