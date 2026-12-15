package com.chaos.authorization.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEvent;
import com.chaos.authorization.captcha.CaptchaChallenge;
import com.chaos.authorization.captcha.CaptchaController;
import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.code.SendCodeClientAuthenticator;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.email.DefaultEmailCodeService;
import com.chaos.authorization.email.EmailCodeController;
import com.chaos.authorization.email.InMemoryEmailCodeStore;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.ChaosGrantAuthenticationHandler;
import com.chaos.authorization.grant.ChaosGrantAuthenticationProvider;
import com.chaos.authorization.grant.ChaosGrantAuthenticationToken;
import com.chaos.authorization.kickout.NoopAuthorizationKickoutService;
import com.chaos.authorization.sms.DefaultSmsCodeService;
import com.chaos.authorization.sms.InMemorySmsCodeStore;
import com.chaos.authorization.sms.SmsCodeController;
import com.chaos.core.net.ForwardedClientIpResolver;
import com.chaos.core.ratelimit.RateLimitContext;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.security.api.auth.LoginUser;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

/**
 * 认证端点配额（短信发码、登录、图形验证码）测试。
 */
class AuthorizationRateLimiterTest {

    /**
     * 邮箱发码：按客户端 IP、邮箱（忽略大小写）与全局三个维度限流，超限返回 429。
     */
    @Test
    void shouldLimitEmailSendPerIpPerEmailAndGlobally() {
        ChaosAuthorizationProperties.RateLimit config = new ChaosAuthorizationProperties.RateLimit();
        config.getEmailSend().setPerIp(new RateQuota(2, Duration.ofMinutes(1)));
        config.getEmailSend().setPerEmail(new RateQuota(1, Duration.ofHours(1)));
        config.getEmailSend().setGlobal(new RateQuota(3, Duration.ofMinutes(1)));
        AuthorizationRateLimiter limiter = new AuthorizationRateLimiter(new InMemoryRateLimiter(), config);
        AtomicInteger sent = new AtomicInteger();
        DefaultEmailCodeService service = new DefaultEmailCodeService(
                new InMemoryEmailCodeStore(100),
                message -> sent.incrementAndGet(),
                null,
                6,
                Duration.ofMinutes(5),
                Duration.ZERO,
                false,
                limiter);
        EmailCodeController controller = new EmailCodeController(
                service, new ForwardedClientIpResolver(List.of("10.0.0.0/8")), emailClientAuthenticator());

        assertThat(sendEmail(controller, "a1@example.com", "1.1.1.1").getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map<String, Object>> sameEmail = sendEmail(controller, "A1@Example.com", "2.2.2.2");
        assertThat(sameEmail.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(sameEmail.getBody()).containsEntry("error", "rate_limited");

        assertThat(sendEmail(controller, "a2@example.com", "1.1.1.1").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sendEmail(controller, "a3@example.com", "1.1.1.1").getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        assertThat(sendEmail(controller, "a4@example.com", "3.3.3.3").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sendEmail(controller, "a5@example.com", "4.4.4.4").getStatusCode())
                .as("全局配额 3 次")
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(sent).hasValue(3);

        assertThat(sendEmail(controller, "not-an-email", "5.5.5.5").getBody())
                .containsEntry("error", "invalid_email");
    }

    /**
     * 短信发码：按客户端 IP（可信代理解析）、手机号与全局三个维度限流，超限返回 429。
     */
    @Test
    void shouldLimitSmsSendPerIpPerMobileAndGlobally() {
        ChaosAuthorizationProperties.RateLimit config = new ChaosAuthorizationProperties.RateLimit();
        config.getSmsSend().setPerIp(new RateQuota(2, Duration.ofMinutes(1)));
        config.getSmsSend().setPerMobile(new RateQuota(1, Duration.ofHours(1)));
        config.getSmsSend().setGlobal(new RateQuota(3, Duration.ofMinutes(1)));
        AuthorizationRateLimiter limiter = new AuthorizationRateLimiter(new InMemoryRateLimiter(), config);
        AtomicInteger sent = new AtomicInteger();
        DefaultSmsCodeService service = new DefaultSmsCodeService(
                new InMemorySmsCodeStore(100),
                (tenant, mobile, code, ttl) -> sent.incrementAndGet(),
                null,
                6,
                Duration.ofMinutes(5),
                Duration.ZERO,
                false,
                limiter);
        SmsCodeController controller =
                new SmsCodeController(service, new ForwardedClientIpResolver(List.of("10.0.0.0/8")));

        assertThat(send(controller, "13800000001", "1.1.1.1").getStatusCode()).isEqualTo(HttpStatus.OK);
        // 同一手机号第二次：按手机号限流
        ResponseEntity<Map<String, Object>> sameMobile = send(controller, "138-0000-0001", "2.2.2.2");
        assertThat(sameMobile.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(sameMobile.getBody()).containsEntry("error", "rate_limited");
        assertThat(sameMobile.getHeaders().getFirst("Retry-After")).isEqualTo("60");

        // 同一 IP（经可信代理转发）换号码：第 2 次放行、第 3 次按 IP 限流
        assertThat(send(controller, "13800000002", "1.1.1.1").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(send(controller, "13800000003", "1.1.1.1").getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        // 全局配额 3：第 3 条成功发出后其余 IP / 号码也被拒绝
        assertThat(send(controller, "13800000004", "3.3.3.3").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(send(controller, "13800000005", "4.4.4.4").getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(sent).hasValue(3);

        // 非法手机号不消耗手机号与全局配额，仍按 400 返回
        assertThat(send(controller, "abc", "5.5.5.5").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    /**
     * 登录：password / sms_code 按客户端 IP 限流，超限时不调用业务登录、抛出 rate_limited 并记录失败审计；
     * 未纳入配置的 grant_type 不受影响。
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldLimitLoginGrantsPerClientIp() {
        ChaosAuthorizationProperties.RateLimit config = new ChaosAuthorizationProperties.RateLimit();
        config.getLogin().setPerIp(new RateQuota(1, Duration.ofMinutes(1)));
        AuthorizationRateLimiter limiter = new AuthorizationRateLimiter(new InMemoryRateLimiter(), config);
        AtomicInteger handlerCalls = new AtomicInteger();
        LoginUser user = new LoginUser("1001", "alice", "", Set.of(), Set.of());
        ChaosGrantAuthenticationHandler handler = new ChaosGrantAuthenticationHandler() {
            @Override
            public AuthorizationGrantType grantType() {
                return ChaosAuthorizationGrantTypes.PASSWORD;
            }

            @Override
            public LoginUser authenticate(Map<String, Object> parameters) {
                handlerCalls.incrementAndGet();
                return user;
            }
        };
        OAuth2TokenGenerator<OAuth2Token> tokenGenerator = mock(OAuth2TokenGenerator.class);
        when(tokenGenerator.generate(any(OAuth2TokenContext.class))).thenReturn(new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER, "access", Instant.now(), Instant.now().plusSeconds(60)));
        List<AuditEvent> events = new ArrayList<>();
        ChaosGrantAuthenticationProvider provider = new ChaosGrantAuthenticationProvider(
                List.of(handler),
                new InMemoryOAuth2AuthorizationService(),
                tokenGenerator,
                new NoopAuthorizationKickoutService(),
                null,
                events::add,
                limiter);
        RegisteredClient client = RegisteredClient.withId("client-1")
                .clientId("chaos-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientSecret("{noop}secret")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .build();
        OAuth2ClientAuthenticationToken clientPrincipal = new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "{noop}secret");
        AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return "https://auth.example.com";
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return AuthorizationServerSettings.builder().build();
            }
        });

        provider.authenticate(new ChaosGrantAuthenticationToken(ChaosAuthorizationGrantTypes.PASSWORD, clientPrincipal,
                Map.of("username", "alice", "password", "p", "ip", "1.1.1.1")));
        assertThatThrownBy(() -> provider.authenticate(new ChaosGrantAuthenticationToken(
                ChaosAuthorizationGrantTypes.PASSWORD, clientPrincipal,
                Map.of("username", "alice", "password", "p", "ip", "1.1.1.1"))))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex -> assertThat(
                        ex.getError().getErrorCode()).isEqualTo(AuthorizationRateLimiter.RATE_LIMITED_ERROR));
        assertThat(handlerCalls).hasValue(1);
        assertThat(events).extracting(AuditEvent::action)
                .containsExactly(AuditAction.AUTH_LOGIN_SUCCESS, AuditAction.AUTH_LOGIN_FAILURE);

        // 其他 IP 不受影响；未纳入配置的 grant_type 不计数
        provider.authenticate(new ChaosGrantAuthenticationToken(ChaosAuthorizationGrantTypes.PASSWORD, clientPrincipal,
                Map.of("username", "alice", "password", "p", "ip", "2.2.2.2")));
        assertThat(limiter.tryAcquireLogin("custom_grant", "1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquireLogin(ChaosAuthorizationGrantTypes.SMS_CODE.getValue(), "1.1.1.1")).isFalse();
    }

    @AfterEach
    void resetContext() {
        AuthorizationServerContextHolder.resetContext();
    }

    /**
     * 图形验证码创建按客户端 IP 限流，超限返回 429 且不生成验证码。
     */
    @Test
    void shouldLimitCaptchaCreationPerClientIp() {
        ChaosAuthorizationProperties.RateLimit config = new ChaosAuthorizationProperties.RateLimit();
        config.getCaptcha().setPerIp(new RateQuota(1, Duration.ofMinutes(1)));
        AtomicInteger created = new AtomicInteger();
        CaptchaService captchaService = new CaptchaService() {
            @Override
            public CaptchaChallenge create() {
                created.incrementAndGet();
                return new CaptchaChallenge("id", "data:image/png;base64,", 120);
            }

            @Override
            public boolean verify(String captchaId, String answer) {
                return false;
            }
        };
        CaptchaController controller = new CaptchaController(
                captchaService,
                new AuthorizationRateLimiter(new InMemoryRateLimiter(), config),
                new ForwardedClientIpResolver());

        assertThat(controller.create(request("9.9.9.9", null)).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<CaptchaChallenge> limited = controller.create(request("9.9.9.9", null));
        assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(limited.getBody()).isNull();
        // 未配置可信代理时不信任客户端自报的 X-Forwarded-For
        assertThat(controller.create(request("9.9.9.9", "8.8.8.8")).getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(controller.create(request("7.7.7.7", null)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(created).hasValue(2);
    }

    /**
     * 维度关闭、整体关闭与限流后端故障（fail-open / fail-closed）。
     */
    @Test
    void shouldHonourDisabledDimensionsAndBackendFailurePolicy() {
        ChaosAuthorizationProperties.RateLimit config = new ChaosAuthorizationProperties.RateLimit();
        List<RateLimitContext> contexts = new ArrayList<>();
        RateLimiter recording = context -> {
            contexts.add(context);
            return true;
        };
        AuthorizationRateLimiter limiter = new AuthorizationRateLimiter(recording, config);
        assertThat(limiter.tryAcquireSmsSendByIp("1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquireSmsSendByMobileAndGlobal("13800000001")).isTrue();
        assertThat(limiter.tryAcquireCaptcha("1.1.1.1")).isTrue();
        assertThat(limiter.tryAcquireSmsSendByIp(null)).isTrue();
        // 默认：短信 IP 10/分钟、手机号 10/小时、全局 1000/分钟；验证码 IP 30/分钟，全局关闭
        assertThat(contexts).extracting(RateLimitContext::permits).containsExactly(10, 10, 1000, 30);
        assertThat(contexts).extracting(RateLimitContext::window).containsExactly(
                Duration.ofMinutes(1), Duration.ofHours(1), Duration.ofMinutes(1), Duration.ofMinutes(1));
        assertThat(contexts.get(1).key()).doesNotContain("1.1.1.1").contains("13800000001");

        config.setEnabled(false);
        contexts.clear();
        assertThat(limiter.tryAcquireLogin("password", "1.1.1.1")).isTrue();
        assertThat(contexts).isEmpty();

        config.setEnabled(true);
        RateLimiter broken = context -> {
            throw new IllegalStateException("redis down");
        };
        AuthorizationRateLimiter failOpen = new AuthorizationRateLimiter(broken, config);
        assertThat(failOpen.tryAcquireLogin("password", "1.1.1.1")).isTrue();
        config.setFailOpen(false);
        assertThat(failOpen.tryAcquireLogin("password", "1.1.1.1")).isFalse();
    }

    /**
     * token 端点：rate_limited 错误返回 429 + Retry-After，其余 OAuth2 错误保持 400。
     */
    @Test
    void tokenErrorHandlerShouldReturn429ForRateLimitedErrors() throws Exception {
        RateLimitAwareTokenErrorResponseHandler handler = new RateLimitAwareTokenErrorResponseHandler(60);

        MockHttpServletResponse limited = new MockHttpServletResponse();
        handler.onAuthenticationFailure(new MockHttpServletRequest(), limited, new OAuth2AuthenticationException(
                new OAuth2Error(AuthorizationRateLimiter.RATE_LIMITED_ERROR, "too many", null)));
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getHeader("Retry-After")).isEqualTo("60");
        assertThat(limited.getContentAsString()).contains("rate_limited");

        MockHttpServletResponse invalid = new MockHttpServletResponse();
        handler.onAuthenticationFailure(new MockHttpServletRequest(), invalid,
                new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT)));
        assertThat(invalid.getStatus()).isEqualTo(400);
        assertThat(invalid.getHeader("Retry-After")).isNull();
    }

    private static ResponseEntity<Map<String, Object>> send(SmsCodeController controller, String mobile, String ip) {
        return controller.send(mobile, "", null, null, null, request("10.0.0.5", ip));
    }

    private static ResponseEntity<Map<String, Object>> sendEmail(EmailCodeController controller, String email, String ip) {
        MockHttpServletRequest request = request("10.0.0.5", ip);
        request.addHeader("Authorization", "Basic " + java.util.Base64.getEncoder()
                .encodeToString("web:web-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return controller.send(email, "", null, null, null, null, request);
    }

    private static SendCodeClientAuthenticator emailClientAuthenticator() {
        RegisteredClient client = RegisteredClient.withId("web")
                .clientId("web")
                .clientSecret("{noop}web-secret")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(ChaosAuthorizationGrantTypes.EMAIL_CODE)
                .build();
        return new SendCodeClientAuthenticator(new InMemoryRegisteredClientRepository(client),
                PasswordEncoderFactories.createDelegatingPasswordEncoder());
    }

    private static MockHttpServletRequest request(String remoteAddr, String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) {
            request.addHeader("X-Forwarded-For", forwardedFor);
        }
        return request;
    }
}
