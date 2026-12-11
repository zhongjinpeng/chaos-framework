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
 * {@link RedisEmailCodeStore} 单元测试。
 *
 * @author Michael
 * @since 4.3.0
 */
class RedisEmailCodeStoreTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldAcquireCooldownSaveAndAtomicallyConsumeEmailCodeDigest() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        RedisEmailCodeStore store = new RedisEmailCodeStore(redisTemplate, "chaos:test:email");

        when(valueOps.setIfAbsent("chaos:test:email:cooldown:tenant-a:alice@example.com", "1", Duration.ofSeconds(60)))
                .thenReturn(Boolean.TRUE, Boolean.FALSE);
        assertThat(store.tryAcquireSendCooldown("tenant-a", "alice@example.com", Duration.ofSeconds(60))).isTrue();
        assertThat(store.tryAcquireSendCooldown("tenant-a", "alice@example.com", Duration.ofSeconds(60))).isFalse();

        store.releaseSendCooldown("tenant-a", "alice@example.com");
        verify(redisTemplate).delete("chaos:test:email:cooldown:tenant-a:alice@example.com");

        store.save("tenant-a", "alice@example.com", "digest-abc", Duration.ofMinutes(5));
        verify(valueOps).set("chaos:test:email:code:tenant-a:alice@example.com", "digest-abc", Duration.ofMinutes(5));

        when(redisTemplate.execute(
                any(RedisScript.class),
                eq(List.of("chaos:test:email:code:tenant-a:alice@example.com")),
                eq("digest-abc"),
                eq("5")))
                .thenReturn(1L, 0L);

        assertThat(store.consume("tenant-a", "alice@example.com", "digest-abc")).isTrue();
        assertThat(store.consume("tenant-a", "alice@example.com", "digest-abc")).isFalse();
        assertThat(store.consume("tenant-a", " ", "digest-abc")).isFalse();
    }
}
