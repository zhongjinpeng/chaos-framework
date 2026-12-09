package com.chaos.authorization.sms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chaos.authorization.ratelimit.AuthorizationRateLimiter;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 短信验证码服务防刷测试。
 */
class DefaultSmsCodeServiceTest {

    private final List<String> sentMobiles = new ArrayList<>();

    private final List<String> sentCodes = new ArrayList<>();

    private final DefaultSmsCodeService service = new DefaultSmsCodeService(
            new InMemorySmsCodeStore(100),
            (tenant, mobile, code, ttl) -> {
                sentMobiles.add(mobile);
                sentCodes.add(code);
            },
            null,
            6,
            Duration.ofMinutes(5),
            Duration.ofSeconds(60),
            false);

    /**
     * 回归：冷却 key 曾包含客户端随意填写的 tenant_id，换租户即可无限次向同一手机号发短信。
     */
    @Test
    void shouldApplySendCooldownPerMobileRegardlessOfTenant() {
        assertThat(service.sendCode("1", "13800138000", null, null)).isEqualTo(DefaultSmsCodeService.SendResult.SENT);

        assertThat(service.sendCode("2", "13800138000", null, null))
                .isEqualTo(DefaultSmsCodeService.SendResult.RATE_LIMITED);
        assertThat(service.sendCode("", "13800138000", null, null))
                .isEqualTo(DefaultSmsCodeService.SendResult.RATE_LIMITED);
        assertThat(sentMobiles).hasSize(1);
    }

    /**
     * 回归：手机号只做 trim，加空格、横线或 + 号即可绕过冷却。
     */
    @Test
    void shouldNormalizeMobileFormattingForCooldown() {
        assertThat(service.sendCode("t", "+86 138-0013-8000", null, null))
                .isEqualTo(DefaultSmsCodeService.SendResult.SENT);

        assertThat(service.sendCode("t", "86 13800138000", null, null))
                .isEqualTo(DefaultSmsCodeService.SendResult.RATE_LIMITED);
        assertThat(service.sendCode("t", "(86)138 0013 8000", null, null))
                .isEqualTo(DefaultSmsCodeService.SendResult.RATE_LIMITED);
        assertThat(sentMobiles).containsExactly("+86 138-0013-8000");
    }

    /**
     * 验证码按规范化后的手机号存储，发码与登录时格式不同也能核验；仍按租户隔离。
     */
    @Test
    void shouldVerifyCodeAcrossMobileFormatsButNotAcrossTenants() {
        service.sendCode("tenant-a", "+86 138-0013-8000", null, null);
        String code = sentCodes.getFirst();

        assertThat(service.verify("tenant-b", "8613800138000", code)).isFalse();
        assertThat(service.verify("tenant-a", "8613800138000", code)).isTrue();
    }

    /**
     * 不含任何数字的手机号直接拒绝，不占用冷却也不发短信。
     */
    @Test
    void shouldRejectMobileWithoutDigits() {
        assertThat(service.sendCode("t", " + - ", null, null)).isEqualTo(DefaultSmsCodeService.SendResult.INVALID_MOBILE);
        assertThat(sentMobiles).isEmpty();
    }

    /**
     * 手机号或全局配额拒绝时没有发码，不能占用冷却：配额恢复后应能立即发送。
     */
    @Test
    void shouldReleaseCooldownWhenQuotaRejects() {
        AuthorizationRateLimiter rateLimiter = mock(AuthorizationRateLimiter.class);
        when(rateLimiter.tryAcquireSmsSendByIp(any())).thenReturn(true);
        when(rateLimiter.tryAcquireSmsSendByMobileAndGlobal("13800138000")).thenReturn(false, true);
        DefaultSmsCodeService limited = new DefaultSmsCodeService(
                new InMemorySmsCodeStore(100),
                (tenant, mobile, code, ttl) -> sentMobiles.add(mobile),
                null,
                6,
                Duration.ofMinutes(5),
                Duration.ofSeconds(60),
                false,
                rateLimiter);

        assertThat(limited.sendCode("t", "13800138000", null, null, "10.0.0.1"))
                .isEqualTo(DefaultSmsCodeService.SendResult.RATE_LIMITED);
        assertThat(sentMobiles).isEmpty();

        assertThat(limited.sendCode("t", "13800138000", null, null, "10.0.0.1"))
                .isEqualTo(DefaultSmsCodeService.SendResult.SENT);
        assertThat(limited.sendCode("t", "13800138000", null, null, "10.0.0.1"))
                .as("成功发送后正常进入冷却")
                .isEqualTo(DefaultSmsCodeService.SendResult.RATE_LIMITED);
        assertThat(sentMobiles).containsExactly("13800138000");
    }

    /**
     * 短信网关发送失败时用户没收到验证码，冷却必须释放，否则要等冷却结束才能重发。
     */
    @Test
    void shouldReleaseCooldownWhenSenderFails() {
        java.util.concurrent.atomic.AtomicBoolean failNext = new java.util.concurrent.atomic.AtomicBoolean(true);
        DefaultSmsCodeService flaky = new DefaultSmsCodeService(
                new InMemorySmsCodeStore(100),
                (tenant, mobile, code, ttl) -> {
                    if (failNext.getAndSet(false)) {
                        throw new IllegalStateException("sms gateway unavailable");
                    }
                    sentMobiles.add(mobile);
                },
                null,
                6,
                Duration.ofMinutes(5),
                Duration.ofSeconds(60),
                false);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> flaky.sendCode("t", "13800138000", null, null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(flaky.sendCode("t", "13800138000", null, null)).isEqualTo(DefaultSmsCodeService.SendResult.SENT);
        assertThat(sentMobiles).containsExactly("13800138000");
    }
}
