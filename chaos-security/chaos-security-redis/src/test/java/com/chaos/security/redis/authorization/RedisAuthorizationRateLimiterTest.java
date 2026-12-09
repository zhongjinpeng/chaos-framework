package com.chaos.security.redis.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.chaos.core.ratelimit.RateLimitContext;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * {@link RedisAuthorizationRateLimiter} 单元测试。
 */
class RedisAuthorizationRateLimiterTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldEvaluateSlidingWindowScriptWithContextWindow() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        when(template.execute(any(RedisScript.class), anyList(), any(), any())).thenReturn(1L, 0L);
        RedisAuthorizationRateLimiter limiter = new RedisAuthorizationRateLimiter(template, "chaos:test:rl:");

        RateLimitContext perHour = RateLimitContext.perWindow("sms-send:mobile:{138}", 20, Duration.ofHours(1));
        assertThat(limiter.tryAcquire(perHour)).isTrue();
        assertThat(limiter.tryAcquire(perHour)).isFalse();
        verify(template, org.mockito.Mockito.times(2)).execute(any(RedisScript.class),
                eq(List.of("chaos:test:rl:{sms-send:mobile:_138_}:w3600000")), eq("3600000"), eq("20"));
        assertThat(limiter.keyPrefix()).isEqualTo("chaos:test:rl");
    }

    @Test
    void shouldRejectNonPositivePermitsAndBlankKeys() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        RedisAuthorizationRateLimiter limiter = new RedisAuthorizationRateLimiter(template, null);

        assertThat(limiter.tryAcquire(new RateLimitContext("k", 0))).isFalse();
        assertThatThrownBy(() -> limiter.tryAcquire(new RateLimitContext(" ", 1)))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(template);
        assertThat(limiter.keyPrefix()).isEqualTo(RedisAuthorizationRateLimiter.DEFAULT_KEY_PREFIX);
    }
}
