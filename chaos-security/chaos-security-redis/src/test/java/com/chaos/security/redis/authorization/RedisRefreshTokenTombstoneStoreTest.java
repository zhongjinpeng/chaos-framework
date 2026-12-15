package com.chaos.security.redis.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.authorization.token.RefreshTokenTombstone;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * {@link RedisRefreshTokenTombstoneStore} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class RedisRefreshTokenTombstoneStoreTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldPutAndAtomicallyConsumeRefreshTokenTombstone() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        RedisRefreshTokenTombstoneStore store =
                new RedisRefreshTokenTombstoneStore(redisTemplate, "chaos:test:tombstone");
        RefreshTokenTombstone tombstone = new RefreshTokenTombstone("auth-1", "tenant-a", "1001", "client-1");

        store.put("hash-1", tombstone, Duration.ofMinutes(30));
        String encoded = RedisRefreshTokenTombstoneStore.encode(tombstone);
        verify(valueOps).set("chaos:test:tombstone:hash-1", encoded, Duration.ofMinutes(30));

        when(redisTemplate.execute(any(RedisScript.class), eq(List.of("chaos:test:tombstone:hash-1"))))
                .thenReturn(encoded, (String) null);

        assertThat(store.consume("hash-1")).isEqualTo(tombstone);
        assertThat(store.consume("hash-1")).isNull();
        assertThat(store.consume(" ")).isNull();
        assertThat(RedisRefreshTokenTombstoneStore.decode("malformed")).isNull();
    }
}
