package com.chaos.redis.number;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * {@link RedisSequenceStore} 单元测试：验证计数自增与过期时间在单条原子 Lua 脚本内完成。
 */
class RedisSequenceStoreTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldExecuteAtomicLuaScriptWithTtl() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        when(template.getConnectionFactory()).thenReturn(mock(RedisConnectionFactory.class));
        when(template.execute(any(RedisScript.class), eq(List.of("app:order:20261205")), eq("172800000")))
                .thenReturn(1L, 2L);
        RedisSequenceStore store = new RedisSequenceStore(template, "app:");

        assertThat(RedisSequenceStore.INCREMENT_AND_EXPIRE_SCRIPT.getScriptAsString())
                .contains("redis.call('INCR', KEYS[1])")
                .contains("redis.call('PTTL', KEYS[1])")
                .contains("redis.call('PEXPIRE', KEYS[1], ttlMs)");

        assertThat(store.next("order:20261205", Duration.ofDays(2))).isEqualTo(1L);
        assertThat(store.next("order:20261205", Duration.ofDays(2))).isEqualTo(2L);

        verify(template, times(2)).execute(
                any(RedisScript.class), eq(List.of("app:order:20261205")), eq("172800000"));
        verify(template, never()).expire(any(String.class), any(Duration.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldPassZeroTtlWhenNoExpirationAndRejectBlankKeyOrNullReply() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        when(template.getConnectionFactory()).thenReturn(mock(RedisConnectionFactory.class));
        when(template.execute(any(RedisScript.class), eq(List.of("contract")), eq("0")))
                .thenReturn(1L, (Long) null);
        RedisSequenceStore store = new RedisSequenceStore(template, null);

        assertThat(store.next("contract", null)).isEqualTo(1L);
        assertThatThrownBy(() -> store.next("contract", null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> store.next(" ", Duration.ofMinutes(1))).isInstanceOf(IllegalArgumentException.class);
    }
}
