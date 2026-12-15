package com.chaos.redis.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.core.push.PushTicket;
import com.chaos.redis.key.RedisKeyPrefix;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * {@link RedisPushTicketStore} 单元测试。
 */
class RedisPushTicketStoreTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldIssueAndAtomicallyConsumeTicketOnce() {
        Map<String, String> storeMap = new HashMap<>();
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(valueOps);
        org.mockito.Mockito.doAnswer(invocation -> {
            storeMap.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(valueOps).set(any(String.class), any(String.class), any(Duration.class));
        when(template.execute(any(RedisScript.class), any(List.class))).thenAnswer(invocation -> {
            List<String> keys = invocation.getArgument(1);
            return storeMap.remove(keys.getFirst());
        });

        AtomicReference<Instant> current = new AtomicReference<>(Instant.parse("2026-06-01T12:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return current.get();
            }
        };

        RedisPushTicketStore ticketStore = new RedisPushTicketStore(
                template, RedisKeyPrefix.of("order-service"), clock);
        PushTicket issued = ticketStore.issue("tenant-a", "user-1001", Duration.ofSeconds(30));

        assertThat(issued.tenantId()).isEqualTo("tenant-a");
        assertThat(issued.userId()).isEqualTo("user-1001");
        assertThat(storeMap).containsKey("order-service:chaos:push:ticket:" + issued.ticket());
        verify(valueOps).set(
                eq("order-service:chaos:push:ticket:" + issued.ticket()),
                any(String.class),
                eq(Duration.ofSeconds(30)));
        assertThat(RedisPushTicketStore.CONSUME_AND_DELETE_SCRIPT.getScriptAsString())
                .contains("redis.call('GET', KEYS[1])")
                .contains("redis.call('DEL', KEYS[1])");

        // 首次消费成功并立即删除
        assertThat(ticketStore.consume(issued.ticket())).contains(issued);
        // 二次重放消费必须为空
        assertThat(ticketStore.consume(issued.ticket())).isEmpty();
        assertThat(ticketStore.consume(" ")).isEmpty();
        assertThat(ticketStore.consume(null)).isEmpty();
        assertThat(ticketStore.consume("x".repeat(200))).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldRejectExpiredPayloadMalformedDataAndInvalidArguments() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(valueOps);

        AtomicReference<Instant> current = new AtomicReference<>(Instant.parse("2026-06-01T12:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return current.get();
            }
        };

        RedisPushTicketStore store = new RedisPushTicketStore(template, null, clock);
        assertThatThrownBy(() -> store.issue("t1", "u1", Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.issue("t1", "", Duration.ofSeconds(10)))
                .isInstanceOf(IllegalArgumentException.class);

        Map<String, String> map = new HashMap<>();
        org.mockito.Mockito.doAnswer(inv -> {
            map.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(any(String.class), any(String.class), any(Duration.class));
        when(template.execute(any(RedisScript.class), any(List.class))).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(1);
            return map.remove(keys.getFirst());
        });

        PushTicket issued = store.issue("", "platform-admin", Duration.ofSeconds(5));
        current.set(current.get().plusSeconds(6));
        assertThat(store.consume(issued.ticket())).isEmpty();

        map.put("chaos:push:ticket:bad1", "corrupted");
        assertThat(store.consume("bad1")).isEmpty();

        map.put("chaos:push:ticket:bad2", "v1|@@@|dTE|not-a-long");
        assertThat(store.consume("bad2")).isEmpty();
    }
}
