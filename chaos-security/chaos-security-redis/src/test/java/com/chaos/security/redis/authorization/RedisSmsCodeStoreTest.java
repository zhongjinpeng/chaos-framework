package com.chaos.security.redis.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * {@link RedisSmsCodeStore} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class RedisSmsCodeStoreTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldAcquireCooldownSaveAndAtomicallyConsumeSmsCodeDigest() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        RedisSmsCodeStore store = new RedisSmsCodeStore(redisTemplate, "chaos:test:sms");

        when(valueOps.setIfAbsent("chaos:test:sms:cooldown:tenant-a:13800138000", "1", Duration.ofSeconds(60)))
                .thenReturn(Boolean.TRUE, Boolean.FALSE);
        assertThat(store.tryAcquireSendCooldown("tenant-a", "13800138000", Duration.ofSeconds(60))).isTrue();
        assertThat(store.tryAcquireSendCooldown("tenant-a", "13800138000", Duration.ofSeconds(60))).isFalse();

        store.releaseSendCooldown("tenant-a", "13800138000");
        verify(redisTemplate).delete("chaos:test:sms:cooldown:tenant-a:13800138000");

        store.save("tenant-a", "13800138000", "digest-abc", Duration.ofMinutes(5));
        verify(valueOps).set("chaos:test:sms:code:tenant-a:13800138000", "digest-abc", Duration.ofMinutes(5));

        when(redisTemplate.execute(
                any(RedisScript.class),
                eq(List.of("chaos:test:sms:code:tenant-a:13800138000")),
                eq("digest-abc"),
                eq("5")))
                .thenReturn(1L, 0L);

        assertThat(store.consume("tenant-a", "13800138000", "digest-abc")).isTrue();
        assertThat(store.consume("tenant-a", "13800138000", "digest-abc")).isFalse();
        assertThat(store.consume("tenant-a", " ", "digest-abc")).isFalse();
    }
}
