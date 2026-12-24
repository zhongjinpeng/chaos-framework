package com.chaos.authorization.password;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.authorization.captcha.CaptchaChallenge;
import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.security.api.auth.LoginUser;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

class PasswordGrantAuthenticationHandlerTest {

    /**
     * 多租户下同名用户可以存在于不同租户，租户标识必须传到业务身份服务，否则会认成别的租户的同名用户。
     */
    @Test
    void shouldPassTenantIdToUserService() {
        CapturingUserService userService = new CapturingUserService();
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(userService);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("tenant_id", "1910000000000000001");
        parameters.put("username", "admin");
        parameters.put("password", "123456");

        LoginUser user = handler.authenticate(parameters);

        assertThat(user.tenantId()).isEqualTo("1910000000000000001");
        assertThat(userService.tenant).isEqualTo("1910000000000000001");
        assertThat(userService.username).isEqualTo("admin");
        assertThat(userService.password).isEqualTo("123456");
    }

    /**
     * OAuth2 请求参数惯例是下划线，前端框架常写成驼峰；两种写法都要认，避免接入时莫名其妙缺租户。
     */
    @Test
    void shouldSupportCamelTenantId() {
        CapturingUserService userService = new CapturingUserService();
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(userService);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("tenantId", "1910000000000000001");
        parameters.put("username", "admin");
        parameters.put("password", "123456");

        handler.authenticate(parameters);

        assertThat(userService.tenant).isEqualTo("1910000000000000001");
    }

    /**
     * 同时传了 ID 和 code 时以 ID 为准：code 可变，ID 才是稳定标识。
     */
    @Test
    void shouldPreferTenantIdOverTenantCode() {
        CapturingUserService userService = new CapturingUserService();
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(userService);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("tenant_id", "1910000000000000001");
        parameters.put("tenant_code", "demo");
        parameters.put("username", "admin");
        parameters.put("password", "123456");

        handler.authenticate(parameters);

        assertThat(userService.tenant).isEqualTo("1910000000000000001");
    }

    /**
     * 老客户端只会传 tenant_code，不能因为换了参数名就登录不了。
     */
    @Test
    void shouldFallBackToTenantCodeForLegacyClients() {
        CapturingUserService userService = new CapturingUserService();
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(userService);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("tenant_code", "demo");
        parameters.put("username", "admin");
        parameters.put("password", "123456");

        handler.authenticate(parameters);

        assertThat(userService.tenant).isEqualTo("demo");
    }

    /**
     * 缺密码必须直接拒绝，不能带着空密码去调用业务身份服务。
     */
    @Test
    void shouldRejectMissingPassword() {
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(new CapturingUserService());
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("username", "admin");

        assertThatThrownBy(() -> handler.authenticate(parameters))
                .isInstanceOf(OAuth2AuthenticationException.class)
                .hasMessageContaining("parameter is required: password");
    }

    /**
     * 验证码要在查库之前校验，否则撞库攻击仍然能通过登录接口探测用户是否存在。
     */
    @Test
    void shouldVerifyCaptchaBeforeAuthenticatingUser() {
        CapturingUserService userService = new CapturingUserService();
        CapturingCaptchaService captchaService = new CapturingCaptchaService(true);
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(userService, captchaService);
        Map<String, Object> parameters = passwordParameters();
        parameters.put("captcha_id", "challenge-1");
        parameters.put("captcha_code", "ABCD");

        handler.authenticate(parameters);

        assertThat(captchaService.captchaId).isEqualTo("challenge-1");
        assertThat(captchaService.answer).isEqualTo("ABCD");
        assertThat(userService.username).isEqualTo("admin");
    }

    /**
     * 验证码错误按认证失败处理，不泄露是验证码错还是账号密码错。
     */
    @Test
    void shouldRejectInvalidCaptcha() {
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(
                new CapturingUserService(), new CapturingCaptchaService(false));
        Map<String, Object> parameters = passwordParameters();
        parameters.put("captcha_id", "challenge-1");
        parameters.put("captcha_code", "WRONG");

        assertThatThrownBy(() -> handler.authenticate(parameters))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                        ex -> assertThat(ex.getError().getErrorCode()).isEqualTo("invalid_captcha"));
    }

    /**
     * 开启验证码后缺少验证码参数必须拒绝，不能退化成「没传就不校验」。
     */
    @Test
    void shouldRequireCaptchaParametersWhenCaptchaIsEnabled() {
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(
                new CapturingUserService(), new CapturingCaptchaService(true));

        assertThatThrownBy(() -> handler.authenticate(passwordParameters()))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex -> {
                    assertThat(ex.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.INVALID_REQUEST);
                    assertThat(ex.getMessage()).contains("captcha_id");
                });
    }

    /**
     * 业务身份服务使用 Spring Security 认证异常；password grant 必须将其转换为标准 OAuth2 错误，
     * 不能让异常落入安全过滤器的默认入口并返回空 401。
     */
    @Test
    void shouldTranslateAuthenticationExceptionToInvalidGrant() {
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(
                new BadCredentialsUserService());

        assertThatThrownBy(() -> handler.authenticate(passwordParameters()))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex -> {
                    assertThat(ex.getError().getErrorCode())
                            .isEqualTo(OAuth2ErrorCodes.INVALID_GRANT);
                    assertThat(ex.getError().getDescription())
                            .isEqualTo("username or password is invalid");
                    assertThat(ex.getCause()).isInstanceOf(BadCredentialsException.class);
                });
    }

    /**
     * 连续认证失败达到阈值后必须锁定，锁定期内不再调用业务身份服务。
     */
    @Test
    void shouldLockAccountAfterRepeatedFailures() {
        FailingUserService userService = new FailingUserService();
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(
                userService, null, new InMemoryLoginFailureLimiter(2, java.time.Duration.ofMinutes(15), 100));

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> handler.authenticate(passwordParameters()))
                    .isInstanceOf(OAuth2AuthenticationException.class);
        }
        Map<String, Object> caseVariant = passwordParameters();
        caseVariant.put("username", "ADMIN");

        assertThatThrownBy(() -> handler.authenticate(caseVariant))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                        ex -> assertThat(ex.getError().getDescription()).contains("too many failed login attempts"));
        assertThat(userService.calls).isEqualTo(2);
    }

    /**
     * 回归：锁定 key 曾只按"客户端传入的租户 + 用户名"计数，每次换一个租户值就能绕开锁定。
     */
    @Test
    void shouldLockAccountEvenWhenAttackerRotatesTenantParameter() {
        FailingUserService userService = new FailingUserService();
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(
                userService, null, new InMemoryLoginFailureLimiter(2, java.time.Duration.ofMinutes(15), 100));

        for (int i = 0; i < 2; i++) {
            Map<String, Object> attempt = passwordParameters();
            attempt.put("tenant_id", "random-tenant-" + i);
            assertThatThrownBy(() -> handler.authenticate(attempt)).isInstanceOf(OAuth2AuthenticationException.class);
        }
        Map<String, Object> next = passwordParameters();
        next.put("tenant_id", "random-tenant-99");

        assertThatThrownBy(() -> handler.authenticate(next))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                        ex -> assertThat(ex.getError().getDescription()).contains("too many failed login attempts"));
        assertThat(userService.calls).isEqualTo(2);
    }

    /**
     * 回归：锁定检查与失败计数曾是两步，并发请求全部通过 isLocked 后才开始计数，
     * 一次突发即可获得远超阈值的猜测次数。
     */
    @Test
    void shouldNotExceedFailureThresholdUnderConcurrentGuesses() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        ChaosAuthorizationUserService slowFailing = new ChaosAuthorizationUserService() {
            @Override
            public LoginUser authenticateByUsername(String username, String password) {
                calls.incrementAndGet();
                try {
                    release.await(500, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                throw new BadCredentialsException("invalid credentials");
            }

            @Override
            public LoginUser loadByMobile(String mobile) {
                return null;
            }
        };
        PasswordGrantAuthenticationHandler handler = new PasswordGrantAuthenticationHandler(
                slowFailing, null, new InMemoryLoginFailureLimiter(3, java.time.Duration.ofMinutes(15), 100));
        int threads = 10;
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(threads)) {
            java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    assertThatThrownBy(() -> handler.authenticate(passwordParameters()))
                            .isInstanceOf(OAuth2AuthenticationException.class);
                    return null;
                }));
            }
            start.countDown();
            for (java.util.concurrent.Future<?> future : futures) {
                future.get(5, java.util.concurrent.TimeUnit.SECONDS);
            }
            release.countDown();
        }

        assertThat(calls.get()).isEqualTo(3);
    }

    private static class FailingUserService implements ChaosAuthorizationUserService {

        private int calls;

        @Override
        public LoginUser authenticateByUsername(String username, String password) {
            calls++;
            throw new BadCredentialsException("invalid credentials");
        }

        @Override
        public LoginUser loadByMobile(String mobile) {
            return null;
        }
    }

    private static class BadCredentialsUserService implements ChaosAuthorizationUserService {

        @Override
        public LoginUser authenticateByUsername(String username, String password) {
            throw new BadCredentialsException("internal authentication detail");
        }

        @Override
        public LoginUser loadByMobile(String mobile) {
            return null;
        }
    }

    private Map<String, Object> passwordParameters() {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("username", "admin");
        parameters.put("password", "123456");
        return parameters;
    }

    private static class CapturingCaptchaService implements CaptchaService {

        private final boolean valid;

        private String captchaId;

        private String answer;

        private CapturingCaptchaService(boolean valid) {
            this.valid = valid;
        }

        @Override
        public CaptchaChallenge create() {
            return null;
        }

        @Override
        public boolean verify(String captchaId, String answer) {
            this.captchaId = captchaId;
            this.answer = answer;
            return valid;
        }
    }

    private static class CapturingUserService implements ChaosAuthorizationUserService {

        private String tenant;

        private String username;

        private String password;

        @Override
        public LoginUser authenticateByUsername(String username, String password) {
            return authenticateByUsername("", username, password);
        }

        @Override
        public LoginUser authenticateByUsername(String tenant, String username, String password) {
            this.tenant = tenant;
            this.username = username;
            this.password = password;
            return new LoginUser("1", username, tenant, Set.of("admin"), Set.of("sys:user:list"));
        }

        @Override
        public LoginUser loadByMobile(String mobile) {
            return null;
        }
    }

    @Test
    void infrastructureFailuresNeverCountAsInvalidPasswords() {
        var limiter = org.mockito.Mockito.mock(com.chaos.authorization.password.LoginFailureLimiter.class);
        var users = org.mockito.Mockito.mock(ChaosAuthorizationUserService.class);
        org.mockito.Mockito.when(limiter.tryAcquireAttempt(org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        var handler = new PasswordGrantAuthenticationHandler(users, null, limiter);
        var serverError = new OAuth2AuthenticationException(new org.springframework.security.oauth2.core.OAuth2Error("server_error"));
        org.mockito.Mockito.when(users.authenticateByUsername("", "alice", "correct"))
                .thenThrow(serverError)
                .thenThrow(new org.springframework.security.authentication.InternalAuthenticationServiceException("db failed"));
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> handler.authenticate(Map.of("username", "alice", "password", "correct")))
                    .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                            ex -> assertThat(ex.getError().getErrorCode()).isEqualTo("server_error"));
        }
        org.mockito.Mockito.verify(limiter, org.mockito.Mockito.never()).recordFailure(org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.verify(limiter, org.mockito.Mockito.times(2)).releaseAttempt("t::alice");
        org.mockito.Mockito.verify(limiter, org.mockito.Mockito.times(2)).releaseAttempt("a:alice");
    }


    /**
     * 租户维度与账号维度的锁定 key 使用不同前缀：tenant_id=* 时也不能落到同一个计数器上。
     */
    @Test
    void shouldKeepTenantAndAccountLockKeysDistinct() {
        assertThat(PasswordGrantAuthenticationHandler.lockKey("*", "Alice"))
                .isNotEqualTo(PasswordGrantAuthenticationHandler.accountLockKey("alice"));
        assertThat(PasswordGrantAuthenticationHandler.lockKey("t1", "Alice")).isEqualTo("t:t1:alice");
        assertThat(PasswordGrantAuthenticationHandler.accountLockKey(" Alice ")).isEqualTo("a:alice");
    }

    /**
     * 关闭全局账号键后只按“租户 + 登录名”计数：一个租户的失败不会锁住其他租户的同名账号。
     */
    @Test
    void shouldNotTouchGlobalAccountKeyWhenDisabled() {
        var limiter = org.mockito.Mockito.mock(com.chaos.authorization.password.LoginFailureLimiter.class);
        var users = org.mockito.Mockito.mock(ChaosAuthorizationUserService.class);
        org.mockito.Mockito.when(limiter.tryAcquireAttempt(org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        org.mockito.Mockito.when(users.authenticateByUsername("t1", "alice", "bad"))
                .thenThrow(new BadCredentialsException("bad"));
        org.mockito.Mockito.when(users.authenticateByUsername("t1", "alice", "bad-infra"))
                .thenThrow(new org.springframework.security.authentication.InternalAuthenticationServiceException("db"));
        var handler = new PasswordGrantAuthenticationHandler(users, null, limiter, false);

        assertThatThrownBy(() -> handler.authenticate(
                Map.of("username", "alice", "password", "bad", "tenant_id", "t1")))
                .isInstanceOf(OAuth2AuthenticationException.class);
        assertThatThrownBy(() -> handler.authenticate(
                Map.of("username", "alice", "password", "bad-infra", "tenant_id", "t1")))
                .isInstanceOf(OAuth2AuthenticationException.class);
        handler.authenticate(Map.of("username", "alice", "password", "ok", "tenant_id", "t1"));

        org.mockito.Mockito.verify(limiter, org.mockito.Mockito.times(3)).tryAcquireAttempt("t:t1:alice");
        org.mockito.Mockito.verify(limiter).releaseAttempt("t:t1:alice");
        org.mockito.Mockito.verify(limiter).reset("t:t1:alice");
        org.mockito.Mockito.verify(limiter, org.mockito.Mockito.never()).tryAcquireAttempt("a:alice");
        org.mockito.Mockito.verify(limiter, org.mockito.Mockito.never()).releaseAttempt("a:alice");
        org.mockito.Mockito.verify(limiter, org.mockito.Mockito.never()).reset("a:alice");
    }

    @Test
    void unlockClearsTenantKeysAndOptionallyTheGlobalKey() {
        var limiter = org.mockito.Mockito.mock(com.chaos.authorization.password.LoginFailureLimiter.class);

        PasswordGrantAuthenticationHandler.unlock(limiter, " Alice ", false, "1001", "acme", " ", null);

        org.mockito.Mockito.verify(limiter).reset("t::alice");
        org.mockito.Mockito.verify(limiter).reset("t:1001:alice");
        org.mockito.Mockito.verify(limiter).reset("t:acme:alice");
        org.mockito.Mockito.verify(limiter, org.mockito.Mockito.never()).reset("a:alice");

        new PasswordGrantAuthenticationHandler(null, null, limiter, false).unlock("alice", true, "1001");

        org.mockito.Mockito.verify(limiter).reset("a:alice");
        // 没有限制器或登录名为空时不做任何事。
        PasswordGrantAuthenticationHandler.unlock(null, "alice", true);
        PasswordGrantAuthenticationHandler.unlock(limiter, " ", true);
    }
}
