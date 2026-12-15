package com.chaos.authorization.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.ratelimit.AuthorizationRateLimiter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * {@link DefaultEmailCodeService} 单元测试。
 *
 * @author Michael
 * @since 4.3.0
 */
class DefaultEmailCodeServiceTest {

    private final List<String> sentEmails = new ArrayList<>();

    private final List<String> sentCodes = new ArrayList<>();

    private final EmailSender recordingSender = message -> {
        sentEmails.add(message.email());
        sentCodes.add(message.code());
    };

    private DefaultEmailCodeService service(boolean requireCaptcha, CaptchaService captchaService,
            AuthorizationRateLimiter rateLimiter, EmailSender sender) {
        return new DefaultEmailCodeService(new InMemoryEmailCodeStore(100), sender, captchaService, 6,
                Duration.ofMinutes(5), Duration.ofSeconds(60), requireCaptcha, rateLimiter);
    }

    @Test
    void shouldNormalizeEmailAndRejectInvalidAddresses() {
        assertThat(DefaultEmailCodeService.normalizeEmail("  Alice@Example.COM ")).isEqualTo("alice@example.com");
        assertThat(DefaultEmailCodeService.normalizeEmail(null)).isEmpty();
        assertThat(DefaultEmailCodeService.normalizeEmail("alice")).isEmpty();
        assertThat(DefaultEmailCodeService.normalizeEmail("@example.com")).isEmpty();
        assertThat(DefaultEmailCodeService.normalizeEmail("a@b@example.com")).isEmpty();
        assertThat(DefaultEmailCodeService.normalizeEmail("alice@localhost")).isEmpty();
        assertThat(DefaultEmailCodeService.normalizeEmail("alice@example..com")).isEmpty();
        assertThat(DefaultEmailCodeService.normalizeEmail("alice@example.com\r\nBcc: x@evil.com")).isEmpty();
        assertThat(DefaultEmailCodeService.normalizeEmail("a,b@example.com")).isEmpty();
        assertThat(DefaultEmailCodeService.normalizeEmail("a".repeat(65) + "@example.com")).isEmpty();
    }

    @Test
    void shouldSendCodeToNormalizedEmailAndVerifyOnce() {
        DefaultEmailCodeService service = service(false, null, null, recordingSender);

        assertThat(service.sendCode("tenant-a", " Alice@Example.com", null, null, "10.0.0.1"))
                .isEqualTo(DefaultEmailCodeService.SendResult.SENT);
        assertThat(sentEmails).containsExactly("alice@example.com");
        String code = sentCodes.getFirst();
        assertThat(code).hasSize(6).containsOnlyDigits();

        assertThat(service.verify("tenant-b", "alice@example.com", code)).as("按租户隔离").isFalse();
        assertThat(service.verify("tenant-a", "ALICE@example.com", code)).isTrue();
        assertThat(service.verify("tenant-a", "alice@example.com", code)).as("一次性消费").isFalse();
    }

    @Test
    void shouldReturnInvalidEmailWithoutSending() {
        DefaultEmailCodeService service = service(false, null, null, recordingSender);

        assertThat(service.sendCode("", "not-an-email", null, null, null))
                .isEqualTo(DefaultEmailCodeService.SendResult.INVALID_EMAIL);
        assertThat(sentEmails).isEmpty();
    }

    @Test
    void shouldApplyCooldownPerEmailRegardlessOfTenantAndCase() {
        DefaultEmailCodeService service = service(false, null, null, recordingSender);

        assertThat(service.sendCode("1", "alice@example.com", null, null, null))
                .isEqualTo(DefaultEmailCodeService.SendResult.SENT);
        assertThat(service.sendCode("2", "ALICE@example.com", null, null, null))
                .isEqualTo(DefaultEmailCodeService.SendResult.RATE_LIMITED);
        assertThat(sentEmails).hasSize(1);
    }

    @Test
    void shouldRequireCaptchaBeforeSending() {
        CaptchaService captchaService = mock(CaptchaService.class);
        when(captchaService.verify("cid", "right")).thenReturn(true);
        DefaultEmailCodeService service = service(true, captchaService, null, recordingSender);

        assertThat(service.sendCode("", "alice@example.com", null, null, null))
                .isEqualTo(DefaultEmailCodeService.SendResult.INVALID_CAPTCHA);
        assertThat(service.sendCode("", "alice@example.com", "cid", "wrong", null))
                .isEqualTo(DefaultEmailCodeService.SendResult.INVALID_CAPTCHA);
        assertThat(sentEmails).isEmpty();

        assertThat(service.sendCode("", "alice@example.com", "cid", "right", null))
                .isEqualTo(DefaultEmailCodeService.SendResult.SENT);
    }

    @Test
    void shouldApplyIpQuotaFirstAndReleaseCooldownWhenAddressQuotaRejects() {
        AuthorizationRateLimiter rateLimiter = mock(AuthorizationRateLimiter.class);
        when(rateLimiter.tryAcquireEmailSendByIp("10.0.0.9")).thenReturn(false);
        when(rateLimiter.tryAcquireEmailSendByIp("10.0.0.1")).thenReturn(true);
        when(rateLimiter.tryAcquireEmailSendByAddressAndGlobal("alice@example.com")).thenReturn(false, true);
        DefaultEmailCodeService service = service(false, null, rateLimiter, recordingSender);

        assertThat(service.sendCode("", "alice@example.com", null, null, "10.0.0.9"))
                .isEqualTo(DefaultEmailCodeService.SendResult.RATE_LIMITED);
        assertThat(service.sendCode("", "alice@example.com", null, null, "10.0.0.1"))
                .isEqualTo(DefaultEmailCodeService.SendResult.RATE_LIMITED);
        assertThat(sentEmails).isEmpty();

        assertThat(service.sendCode("", "alice@example.com", null, null, "10.0.0.1"))
                .as("配额拒绝时释放冷却，恢复后可立即发送")
                .isEqualTo(DefaultEmailCodeService.SendResult.SENT);
    }

    @Test
    void shouldReleaseCooldownWhenSenderFails() {
        AtomicBoolean failNext = new AtomicBoolean(true);
        DefaultEmailCodeService service = service(false, null, null, message -> {
            if (failNext.getAndSet(false)) {
                throw new IllegalStateException("smtp unavailable");
            }
            sentEmails.add(message.email());
        });

        assertThatThrownBy(() -> service.sendCode("", "alice@example.com", null, null, null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(service.sendCode("", "alice@example.com", null, null, null))
                .isEqualTo(DefaultEmailCodeService.SendResult.SENT);
    }

    @Test
    void shouldFailWhenSendingWithoutSender() {
        DefaultEmailCodeService service = service(false, null, null, null);

        assertThatThrownBy(() -> service.sendCode("", "alice@example.com", null, null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EmailSender");
    }

    @Test
    void shouldVerifyProgrammaticallyStoredCode() {
        DefaultEmailCodeService service = service(false, null, null, null);
        service.storeCode("t", "Bob@Example.com", "246810");

        assertThat(service.verify("t", "bob@example.com", "246810")).isTrue();
        assertThatThrownBy(() -> service.storeCode("t", "bob", "1"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
