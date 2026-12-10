package com.chaos.examples.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.sms.SmsCodeVerifier;
import com.chaos.examples.auth.config.ExampleAuthConfiguration;
import com.chaos.security.api.auth.LoginUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * {@code example-auth-server} 身份配置与核心端点测试。
 */
@AutoConfigureRestTestClient
@SpringBootTest(
        classes = ExampleAuthServerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.health.redis.enabled=false")
class ExampleAuthServerTest {

    @Autowired
    private RestTestClient restTestClient;

    @Test
    void shouldAuthenticateDemoUsersAndVerifySmsCodes() {
        ExampleAuthConfiguration config = new ExampleAuthConfiguration();
        ChaosAuthorizationUserService userService = config.chaosAuthorizationUserService();
        SmsCodeVerifier smsVerifier = config.smsCodeVerifier();

        LoginUser admin = userService.authenticateByUsername("admin", "123456");
        assertThat(admin.userId()).isEqualTo("10001");
        assertThat(admin.tenantId()).isEqualTo("tenant-a");
        assertThat(admin.roles()).containsExactly("admin");
        assertThat(admin.permissions()).contains("order:read", "order:create", "order:cancel");

        LoginUser operator = userService.loadByMobile("13900000000");
        assertThat(operator.userId()).isEqualTo("10002");
        assertThat(operator.tenantId()).isEqualTo("tenant-b");

        LoginUser manager = userService.authenticateByUsername("manager", "123456");
        assertThat(manager.tenantId()).isEqualTo("tenant-a");
        assertThat(manager.roles()).containsExactly("crm-manager");
        assertThat(manager.permissions()).contains("crm:points:approve");

        assertThatThrownBy(() -> userService.authenticateByUsername("missing", "123456"))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> userService.authenticateByUsername("admin", "wrong"))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> userService.loadByMobile("13700000000"))
                .isInstanceOf(BadCredentialsException.class);

        assertThat(smsVerifier.verify("13800000000", "123456")).isTrue();
        assertThat(smsVerifier.verify("13800000000", "000000")).isFalse();
    }

    @Test
    void shouldExposeHealthAndJwksEndpoints() {
        restTestClient.get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).value(body -> assertThat(body).contains("UP"));

        restTestClient.get().uri("/oauth2/jwks").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).value(body -> assertThat(body).contains("example-auth-key"));
    }

    /**
     * 刷新令牌时按租户与用户重新加载；用户不存在、已停用或租户不匹配时拒绝刷新。
     */
    @Test
    void shouldReloadUserOnRefreshAndRejectUnknownUser() {
        ChaosAuthorizationUserService userService = new ExampleAuthConfiguration().chaosAuthorizationUserService();
        assertThat(userService.loadByUserId("tenant-b", "10002")).get()
                .extracting(LoginUser::username).isEqualTo("operator");
        assertThatThrownBy(() -> userService.loadByUserId("tenant-a", "10002"))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> userService.loadByUserId("tenant-a", "missing"))
                .isInstanceOf(BadCredentialsException.class);
    }
}
