package com.chaos.authorization.sms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.security.api.auth.LoginUser;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

/**
 * {@link SmsCodeGrantAuthenticationHandler}、{@link DefaultSmsCodeService} 与 {@link SmsCodeController} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class SmsCodeGrantAuthenticationHandlerTest {

    private final LoginUser expectedUser = new LoginUser("1001", "alice", "tenant-a", Set.of("user"), Set.of());

    private final SmsCodeGrantAuthenticationHandler handler = new SmsCodeGrantAuthenticationHandler(
            new com.chaos.authorization.core.ChaosAuthorizationUserService() {
                @Override
                public LoginUser authenticateByUsername(String username, String password) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public LoginUser loadByMobile(String mobile) {
                    return expectedUser;
                }
            },
            (mobile, code) -> "13800138000".equals(mobile) && "123456".equals(code));

    @Test
    void shouldValidateParametersVerifyCodeAndLoadUser() {
        assertThat(handler.grantType()).isEqualTo(ChaosAuthorizationGrantTypes.SMS_CODE);
        assertThat(handler.authenticate(Map.of("mobile", "13800138000", "code", "123456")))
                .isEqualTo(expectedUser);

        assertThatThrownBy(() -> handler.authenticate(Map.of("mobile", "13800138000", "code", "000000")))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex ->
                        assertThat(ex.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.INVALID_GRANT));

        assertThatThrownBy(() -> handler.authenticate(Map.of("mobile", " ")))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex ->
                        assertThat(ex.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.INVALID_REQUEST));
    }

    /**
     * 失败锁定按规范化后的手机号计数：换一种手机号写法不能获得新的失败名额。
     */
    @Test
    void shouldShareFailureLockAcrossMobileFormats() {
        com.chaos.authorization.password.InMemoryLoginFailureLimiter limiter =
                new com.chaos.authorization.password.InMemoryLoginFailureLimiter(3, Duration.ofMinutes(5), 100);
        SmsCodeGrantAuthenticationHandler lockedHandler = new SmsCodeGrantAuthenticationHandler(
                new com.chaos.authorization.core.ChaosAuthorizationUserService() {
                    @Override
                    public LoginUser authenticateByUsername(String username, String password) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public LoginUser loadByMobile(String mobile) {
                        return expectedUser;
                    }
                },
                (mobile, code) -> false,
                limiter);

        for (String mobile : new String[] {"138-0013-8000", "1 3800138000", "13800138000"}) {
            assertThatThrownBy(() -> lockedHandler.authenticate(Map.of("mobile", mobile, "code", "000000")))
                    .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex ->
                            assertThat(ex.getError().getDescription()).isEqualTo("invalid sms code"));
        }
        assertThat(limiter.isLocked("sms:13800138000")).isTrue();
        assertThatThrownBy(() -> lockedHandler.authenticate(Map.of("mobile", "+0013800138000", "code", "000000")))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex ->
                        assertThat(ex.getError().getDescription()).contains("too many failed"));
    }

    @Test
    void shouldIsolateSmsCodeSendCooldownAndOneTimeVerifyAcrossTenants() {
        InMemorySmsCodeStore store = new InMemorySmsCodeStore(100);
        AtomicReference<String> lastSentCode = new AtomicReference<>();
        DefaultSmsCodeService smsService = new DefaultSmsCodeService(
                store,
                (tenant, mobile, code, ttl) -> lastSentCode.set(code),
                new com.chaos.authorization.captcha.CaptchaService() {
                    @Override
                    public com.chaos.authorization.captcha.CaptchaChallenge create() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public boolean verify(String captchaId, String answer) {
                        return "ok".equals(answer);
                    }
                },
                6,
                Duration.ofMinutes(5),
                Duration.ofSeconds(60),
                true);
        SmsCodeController controller = new SmsCodeController(smsService);

        // 缺少图形验证码 -> 400 invalid_captcha
        ResponseEntity<Map<String, Object>> badCaptcha = controller.send("13800138000", "tenant-a", null, "c1", "wrong");
        assertThat(badCaptcha.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badCaptcha.getBody()).containsEntry("error", "invalid_captcha");

        // 发送成功 -> 200
        ResponseEntity<Map<String, Object>> ok = controller.send("13800138000", "tenant-a", null, "c1", "ok");
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        String issuedCode = lastSentCode.get();
        assertThat(issuedCode).hasSize(6);

        // 同一租户冷却期内重发 -> 429 rate_limited
        ResponseEntity<Map<String, Object>> rateLimited = controller.send("13800138000", "tenant-a", null, "c2", "ok");
        assertThat(rateLimited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        // 跨租户不能核验 tenant-a 的验证码，同租户一次性消费成功且不能二次重用
        assertThat(smsService.verify("tenant-b", "13800138000", issuedCode)).isFalse();
        assertThat(smsService.verify("tenant-a", "13800138000", issuedCode)).isTrue();
        assertThat(smsService.verify("tenant-a", "13800138000", issuedCode)).isFalse();

        // SmsCodeGrantAuthenticationHandler 透传 tenant_id 给 loadByMobile(tenant, mobile) 与 verify(tenant, mobile, code)
        smsService.storeCode("tenant-b", "13900001111", "654321");
        SmsCodeGrantAuthenticationHandler multiTenantHandler = new SmsCodeGrantAuthenticationHandler(
                new com.chaos.authorization.core.ChaosAuthorizationUserService() {
                    @Override
                    public LoginUser authenticateByUsername(String username, String password) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public LoginUser loadByMobile(String mobile) {
                        throw new UnsupportedOperationException("should call tenant-aware loadByMobile");
                    }

                    @Override
                    public LoginUser loadByMobile(String tenant, String mobile) {
                        return new LoginUser("2002", "bob", tenant, Set.of("user"), Set.of());
                    }
                },
                smsService);
        LoginUser authenticated = multiTenantHandler.authenticate(
                Map.of("mobile", "13900001111", "code", "654321", "tenant_id", "tenant-b"));
        assertThat(authenticated.tenantId()).isEqualTo("tenant-b");
        assertThat(authenticated.userId()).isEqualTo("2002");
    }
}
