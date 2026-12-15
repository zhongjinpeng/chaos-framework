package com.chaos.redis.id;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.chaos.core.id.SnowflakeNodeLease;
import com.chaos.redis.key.RedisKeyPrefix;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;

/**
 * {@link RedissonSnowflakeNodeAllocator} 单元测试：用内存字典模拟 Redis 键与 Lua 脚本，
 * 验证槽位复用时的时间戳高水位保护。
 */
class RedissonSnowflakeNodeAllocatorTest {

    private static final Duration LEASE = Duration.ofSeconds(30);

    private static final long BASE = 1_800_000_000_000L;

    private final Map<String, String> redis = new ConcurrentHashMap<>();

    @Test
    void highWaterKeyShouldShareClusterHashSlotWithSlotKey() {
        assertThat(RedissonSnowflakeNodeAllocator.highWaterKey("chaos:snowflake-node:app:7"))
                .isEqualTo("{chaos:snowflake-node:app:7}:hwm");
        assertThat(RedissonSnowflakeNodeAllocator.highWaterKey("{app}:chaos:snowflake-node:app:7"))
                .isEqualTo("{app}:chaos:snowflake-node:app:7:hwm");
    }

    /**
     * 时钟较快的前任持有者释放槽位后，时钟较慢的新实例在本机时间越过高水位之前不得复用该槽位。
     */
    @Test
    void slowerClockShouldNotReuseSlotBeforePreviousHighWaterMark() {
        RedissonClient client = fakeRedisson();
        RedissonSnowflakeNodeAllocator probe = new RedissonSnowflakeNodeAllocator(
                client, RedisKeyPrefix.none(), "app", LEASE, fixedClock(new AtomicLong(BASE)));
        int freeSlot = 123;
        for (int slot = 0; slot < RedissonSnowflakeNodeAllocator.SLOT_COUNT; slot++) {
            if (slot != freeSlot) {
                redis.put(probe.slotKey(slot), "someone-else");
            }
        }
        String slotKey = probe.slotKey(freeSlot);
        String highWaterKey = RedissonSnowflakeNodeAllocator.highWaterKey(slotKey);

        AtomicLong fastNow = new AtomicLong(BASE + 10_000);
        RedissonSnowflakeNodeAllocator fast = new RedissonSnowflakeNodeAllocator(
                client, RedisKeyPrefix.none(), "app", LEASE, fixedClock(fastNow));
        SnowflakeNodeLease first = fast.allocate();
        assertThat(first.workerId()).isEqualTo(freeSlot % 32);
        assertThat(first.datacenterId()).isEqualTo(freeSlot / 32);
        assertThat(redis.get(highWaterKey)).isEqualTo(String.valueOf(BASE + 10_000 + LEASE.toMillis()));

        first.close();
        assertThat(redis).doesNotContainKey(slotKey);
        long closeMark = BASE + 10_000 + RedissonSnowflakeNodeAllocator.CLOSE_SAFETY_MARGIN_MILLIS;
        assertThat(redis.get(highWaterKey)).isEqualTo(String.valueOf(closeMark));

        AtomicLong slowNow = new AtomicLong(BASE);
        RedissonSnowflakeNodeAllocator slow = new RedissonSnowflakeNodeAllocator(
                client, RedisKeyPrefix.none(), "app", LEASE, fixedClock(slowNow));
        assertThatThrownBy(slow::allocate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cooling down");
        // 放弃槽位时不得改写前任的高水位，也不得残留占位键
        assertThat(redis).doesNotContainKey(slotKey);
        assertThat(redis.get(highWaterKey)).isEqualTo(String.valueOf(closeMark));

        slowNow.set(closeMark + 1);
        SnowflakeNodeLease second = slow.allocate();
        assertThat(second.workerId()).isEqualTo(freeSlot % 32);
        assertThat(redis.get(highWaterKey)).isEqualTo(String.valueOf(closeMark + 1 + LEASE.toMillis()));
        second.close();
    }

    /**
     * 前任异常退出（未调用 close）时，槽位键过期后高水位仍为"获取时间 + 租期"，新实例同样需要等待。
     */
    @Test
    void crashedHolderHighWaterMarkShouldCoverWholeLease() {
        RedissonClient client = fakeRedisson();
        RedissonSnowflakeNodeAllocator holder = new RedissonSnowflakeNodeAllocator(
                client, RedisKeyPrefix.none(), "crash", LEASE, fixedClock(new AtomicLong(BASE)));
        for (int slot = 1; slot < RedissonSnowflakeNodeAllocator.SLOT_COUNT; slot++) {
            redis.put(holder.slotKey(slot), "someone-else");
        }
        SnowflakeNodeLease lease = holder.allocate();
        String slotKey = holder.slotKey(0);
        // 模拟进程崩溃后槽位键过期
        redis.remove(slotKey);

        AtomicLong now = new AtomicLong(BASE + LEASE.toMillis());
        RedissonSnowflakeNodeAllocator successor = new RedissonSnowflakeNodeAllocator(
                client, RedisKeyPrefix.none(), "crash", LEASE, fixedClock(now));
        assertThatThrownBy(successor::allocate).isInstanceOf(IllegalStateException.class);
        now.incrementAndGet();
        SnowflakeNodeLease next = successor.allocate();
        assertThat(next.workerId()).isZero();
        next.close();
        lease.close();
    }

    private RedissonClient fakeRedisson() {
        RScript script = mock(RScript.class, invocation -> {
            String method = invocation.getMethod().getName();
            if ("scriptLoad".equals(method)) {
                return null;
            }
            if ("eval".equals(method)) {
                Object[] args = invocation.getRawArguments();
                return evalScript((String) args[1], castKeys(args[3]), (Object[]) args[4]);
            }
            throw new UnsupportedOperationException(method);
        });
        return mock(RedissonClient.class, invocation -> {
            String method = invocation.getMethod().getName();
            if ("getScript".equals(method)) {
                return script;
            }
            if ("getBucket".equals(method)) {
                return bucket((String) invocation.getArgument(0));
            }
            throw new UnsupportedOperationException(method);
        });
    }

    @SuppressWarnings("unchecked")
    private RBucket<String> bucket(String key) {
        return mock(RBucket.class, invocation -> switch (invocation.getMethod().getName()) {
            case "setIfAbsent" -> redis.putIfAbsent(key, invocation.getArgument(0)) == null;
            case "get" -> redis.get(key);
            case "set" -> {
                redis.put(key, invocation.getArgument(0));
                yield null;
            }
            default -> throw new UnsupportedOperationException(invocation.getMethod().getName());
        });
    }

    @SuppressWarnings("unchecked")
    private static List<Object> castKeys(Object keys) {
        return (List<Object>) keys;
    }

    private Long evalScript(String lua, List<Object> keys, Object[] argv) {
        String slotKey = (String) keys.get(0);
        if (!Objects.equals(redis.get(slotKey), argv[0])) {
            return 0L;
        }
        if (RedissonSnowflakeNodeAllocator.RENEW_SCRIPT.equals(lua)) {
            String current = redis.get((String) keys.get(1));
            long mark = Long.parseLong((String) argv[2]);
            if (current == null || Long.parseLong(current) < mark) {
                redis.put((String) keys.get(1), String.valueOf(mark));
            }
            return 1L;
        }
        if (RedissonSnowflakeNodeAllocator.RELEASE_SCRIPT.equals(lua)) {
            redis.put((String) keys.get(1), (String) argv[1]);
            redis.remove(slotKey);
            return 1L;
        }
        if (RedissonSnowflakeNodeAllocator.ABANDON_SCRIPT.equals(lua)) {
            redis.remove(slotKey);
            return 1L;
        }
        throw new UnsupportedOperationException(lua);
    }

    private static Clock fixedClock(AtomicLong millis) {
        return new Clock() {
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
                return Instant.ofEpochMilli(millis.get());
            }

            @Override
            public long millis() {
                return millis.get();
            }
        };
    }
}
