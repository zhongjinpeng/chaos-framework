package com.chaos.security.redis.signature;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * {@link RedisNonceStore} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class RedisNonceStoreTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldMarkFirstOccurrenceAndRejectReplay() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        String key = RedisNonceStore.KEY_PREFIX + "app-1:nonce-1";
        when(valueOps.setIfAbsent(key, "1", Duration.ofMinutes(5))).thenReturn(true, false);

        RedisNonceStore store = new RedisNonceStore(redisTemplate);
        assertThat(store.markIfAbsent("app-1", "nonce-1", Duration.ofMinutes(5))).isTrue();
        assertThat(store.markIfAbsent("app-1", "nonce-1", Duration.ofMinutes(5))).isFalse();
    }
}
