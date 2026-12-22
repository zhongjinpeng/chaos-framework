package com.chaos.redis;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.id.SnowflakeNodeLease;
import com.chaos.core.idempotent.IdempotentRecord;
import com.chaos.redis.delay.DelayQueueTemplate;
import com.chaos.redis.delay.DelayedMessage;
import com.chaos.redis.id.RedissonSnowflakeNodeAllocator;
import com.chaos.redis.idempotent.RedissonIdempotentRecordStore;
import com.chaos.redis.idempotent.RedissonIdempotentRepository;
import com.chaos.redis.key.RedisKeyPrefix;
import com.chaos.redis.lock.RedissonDistributedLock;
import com.chaos.core.ratelimit.RateLimitContext;
import com.chaos.redis.lua.LuaScriptExecutor;
import com.chaos.redis.ratelimit.RedissonRateLimiter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Redis 真实基础设施集成测试。
 */
@Testcontainers
class RedisInfrastructureIT {

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7.2-alpine"))
            .withExposedPorts(6379);

    private static RedissonClient redissonClient;

    /**
     * 初始化 Redisson 客户端。
     */
    @BeforeAll
    static void setUp() {
        Config config = new Config();
        config.useSingleServer().setAddress("redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
        redissonClient = Redisson.create(config);
    }

    /**
     * 关闭 Redisson 客户端。
     */
    @AfterAll
    static void tearDown() {
        if (redissonClient != null) {
            redissonClient.shutdown();
        }
    }

    /**
     * 延迟队列：只消费的实例也能取到到期元素；未确认的消息在可见性超时后重投，确认后不再投递。
     */
    @Test
    void delayQueueShouldRedeliverUnackedMessagesToAnyConsumer() throws InterruptedException {
        DelayQueueTemplate producer = new DelayQueueTemplate(redissonClient, RedisKeyPrefix.of("it"));
        DelayQueueTemplate consumer = new DelayQueueTemplate(redissonClient, RedisKeyPrefix.of("it"));
        try {
            producer.offer("delay-orders", "order-1", Duration.ofMillis(200));
            assertThat(consumer.<String>poll("delay-orders", Duration.ofSeconds(1))).isEmpty();

            DelayedMessage<String> first = consumer.take("delay-orders", Duration.ofMillis(300));
            assertThat(first.value()).isEqualTo("order-1");
            assertThat(first.deliveryCount()).isEqualTo(1);
            assertThat(consumer.<String>poll("delay-orders", Duration.ofMillis(300))).isEmpty();

            DelayedMessage<String> redelivered = producer.take("delay-orders", Duration.ofSeconds(30));
            assertThat(redelivered.value()).isEqualTo("order-1");
            assertThat(redelivered.deliveryCount()).isEqualTo(2);
            assertThat(consumer.ack(first)).isFalse();
            assertThat(producer.ack(redelivered)).isTrue();
            assertThat(consumer.<String>poll("delay-orders", Duration.ZERO)).isEmpty();

            producer.offer("delay-orders", "order-2", Duration.ZERO);
            producer.offer("delay-orders", "order-2", Duration.ZERO);
            assertThat((String) consumer.take("delay-orders")).isEqualTo("order-2");
            assertThat((String) consumer.take("delay-orders")).isEqualTo("order-2");
            assertThat(consumer.<String>poll("delay-orders", Duration.ZERO)).isEmpty();
        } finally {
            producer.destroy();
            consumer.destroy();
        }
    }

    /**
     * 延迟队列死信：主动移入、查询、重放后可再次消费，删除后不再出现。
     */
    @Test
    void delayQueueDeadLettersShouldBeReplayable() throws InterruptedException {
        DelayQueueTemplate queue = new DelayQueueTemplate(redissonClient, RedisKeyPrefix.of("it"));
        try {
            queue.offer("dead-orders", "order-1", Duration.ZERO);
            DelayedMessage<String> taken = queue.take("dead-orders", Duration.ofSeconds(30));
            assertThat(queue.deadLetter(taken, "unsupported")).isTrue();
            assertThat(queue.deadLetter(taken, "again")).isFalse();
            assertThat(queue.<String>poll("dead-orders", Duration.ofSeconds(1))).isEmpty();
            assertThat(queue.deadLetters("dead-orders", 0, 10)).singleElement()
                    .satisfies(dead -> assertThat(dead.reason()).isEqualTo("unsupported"));

            assertThat(queue.replayDeadLetter("dead-orders", taken.id(), Duration.ZERO)).isTrue();
            DelayedMessage<String> replayed = queue.take("dead-orders", Duration.ofSeconds(30));
            assertThat(replayed.value()).isEqualTo("order-1");
            assertThat(replayed.deliveryCount()).isEqualTo(1);
            assertThat(queue.deadLetters("dead-orders", 0, 10)).isEmpty();
            assertThat(queue.deadLetter(replayed, "drop")).isTrue();
            assertThat(queue.deleteDeadLetter("dead-orders", replayed.id())).isTrue();
            assertThat(queue.deadLetters("dead-orders", 0, 10)).isEmpty();
        } finally {
            queue.destroy();
        }
    }

    /**
     * Redisson 分布式锁应能在真实 Redis 上加锁和释放。
     */
    @Test
    void shouldAcquireAndReleaseDistributedLock() {
        RedissonDistributedLock lock = new RedissonDistributedLock(redissonClient);

        var handle = lock.tryLock("it:lock:order", Duration.ofSeconds(1), Duration.ofSeconds(10));

        assertThat(handle).isPresent();
        assertThat(redissonClient.getLock("it:lock:order").isLocked()).isTrue();

        handle.get().unlock();

        assertThat(redissonClient.getLock("it:lock:order").isLocked()).isFalse();
    }

    /**
     * 在其他线程释放 watchdog 模式的锁时应按加锁线程释放，而不是泄漏。
     */
    @Test
    void shouldReleaseWatchdogLockFromAnotherThread() throws InterruptedException {
        RedissonDistributedLock lock = new RedissonDistributedLock(redissonClient);
        var handle = lock.tryLock("it:lock:cross-thread", Duration.ZERO, null).orElseThrow();

        Thread other = Thread.ofPlatform().start(handle::unlock);
        other.join();

        assertThat(redissonClient.getLock("it:lock:cross-thread").isLocked()).isFalse();
    }

    /**
     * 雪花节点租约在真实 Redis 上写入并在关闭时收敛时间戳高水位。
     */
    @Test
    void shouldMaintainSnowflakeSlotHighWaterMark() {
        RedissonSnowflakeNodeAllocator allocator = new RedissonSnowflakeNodeAllocator(
                redissonClient, null, "it-snowflake", Duration.ofSeconds(30));
        long before = System.currentTimeMillis();
        SnowflakeNodeLease lease = allocator.allocate();
        int slot = (int) (lease.datacenterId() * 32 + lease.workerId());
        String slotKey = "chaos:snowflake-node:it-snowflake:" + slot;
        String highWaterKey = "{" + slotKey + "}:hwm";
        long acquiredMark = Long.parseLong(
                redissonClient.<String>getBucket(highWaterKey, StringCodec.INSTANCE).get());
        assertThat(acquiredMark).isGreaterThanOrEqualTo(before + 30_000);

        lease.close();

        assertThat(redissonClient.getBucket(slotKey, StringCodec.INSTANCE).isExists()).isFalse();
        long closedMark = Long.parseLong(
                redissonClient.<String>getBucket(highWaterKey, StringCodec.INSTANCE).get());
        assertThat(closedMark).isLessThan(acquiredMark).isGreaterThan(System.currentTimeMillis() - 5_000);
    }

    /**
     * 幂等存储应保证同一个 key 在 TTL 内只写入一次。
     */
    @Test
    void shouldSaveIdempotentKeyOnlyOnce() {
        RedissonIdempotentRepository repository = new RedissonIdempotentRepository(redissonClient);

        assertThat(repository.saveIfAbsent("it:idempotent:order-1", Duration.ofMinutes(1))).isTrue();
        assertThat(repository.saveIfAbsent("it:idempotent:order-1", Duration.ofMinutes(1))).isFalse();
    }

    /**
     * 带指纹占位应在同一脚本内完成占位与指纹比较，令牌可用于比较删除。
     */
    @Test
    void shouldAcquireWithFingerprintAtomically() {
        RedissonIdempotentRepository repository = new RedissonIdempotentRepository(redissonClient);
        String key = "it:idempotent:fp-1";

        com.chaos.core.idempotent.IdempotentAcquisition first = repository.acquire(key, Duration.ofMinutes(1), "aa");
        assertThat(first.isAcquired()).isTrue();
        assertThat(repository.acquire(key, Duration.ofMinutes(1), "aa").outcome())
                .isEqualTo(com.chaos.core.idempotent.IdempotentAcquisition.Outcome.DUPLICATE);
        assertThat(repository.acquire(key, Duration.ofMinutes(1), "bb").outcome())
                .isEqualTo(com.chaos.core.idempotent.IdempotentAcquisition.Outcome.PAYLOAD_MISMATCH);

        repository.release(key, first.ownerToken());
        assertThat(repository.exists(key)).isFalse();
    }

    /**
     * Lua 执行器应能在真实 Redis 上执行原子脚本。
     */
    @Test
    void shouldExecuteLuaScript() {
        LuaScriptExecutor executor = new LuaScriptExecutor(redissonClient);

        Long result = executor.eval(
                "return redis.call('incr', KEYS[1])",
                RScript.ReturnType.LONG,
                List.of("it:lua:counter")
        );

        assertThat(result).isEqualTo(1L);
    }

    /**
     * 幂等 key 删除后应允许再次写入。
     */
    @Test
    void shouldRemoveIdempotentKey() {
        RedissonIdempotentRepository repository = new RedissonIdempotentRepository(redissonClient);

        assertThat(repository.saveIfAbsent("it:idempotent:order-2", Duration.ofMinutes(1))).isTrue();
        repository.remove("it:idempotent:order-2");

        assertThat(repository.saveIfAbsent("it:idempotent:order-2", Duration.ofMinutes(1))).isTrue();
    }

    /**
     * Lua 滑动窗口限流在真实 Redis 上应只放行配置的许可数。
     */
    @Test
    void shouldLimitRequestsWithSlidingWindow() {
        RedissonRateLimiter limiter = new RedissonRateLimiter(redissonClient);
        RateLimitContext context = new RateLimitContext("it:" + System.nanoTime(), 5);

        long allowed = java.util.stream.IntStream.range(0, 20)
                .filter(i -> limiter.tryAcquire(context))
                .count();

        assertThat(allowed).isBetween(5L, 10L);
    }

    /**
     * 响应快照要能跨实例完整还原：状态码、内容类型、响应头和含中文的响应体都不能丢。
     *
     * <p>这里用两个独立的 store 实例读写，等价于"实例 A 处理首次请求、实例 B 收到重复请求"。</p>
     */
    @Test
    void shouldReplayResponseRecordAcrossInstances() {
        RedissonIdempotentRecordStore writer = new RedissonIdempotentRecordStore(redissonClient);
        RedissonIdempotentRecordStore reader = new RedissonIdempotentRecordStore(redissonClient);
        IdempotentRecord record = new IdempotentRecord(
                201,
                "application/json;charset=UTF-8",
                "{\"id\":1,\"name\":\"订单\"}".getBytes(StandardCharsets.UTF_8),
                Map.of("Location", "/orders/1"),
                1_700_000_000_000L);

        writer.save("it:idem:order-3", record, Duration.ofMinutes(1));

        IdempotentRecord replayed = reader.find("it:idem:order-3").orElseThrow();
        assertThat(replayed.statusCode()).isEqualTo(201);
        assertThat(replayed.contentType()).isEqualTo("application/json;charset=UTF-8");
        assertThat(replayed.headers()).containsEntry("Location", "/orders/1");
        assertThat(new String(replayed.body(), StandardCharsets.UTF_8)).contains("订单");
    }

    /**
     * 快照与占位使用不同的 Redis key：释放占位不能把快照一起删掉。
     */
    @Test
    void shouldKeepRecordWhenIdempotentKeyIsReleased() {
        RedissonIdempotentRepository repository = new RedissonIdempotentRepository(redissonClient);
        RedissonIdempotentRecordStore store = new RedissonIdempotentRecordStore(redissonClient);
        IdempotentRecord record = new IdempotentRecord(
                200, "text/plain", "ok".getBytes(StandardCharsets.UTF_8), Map.of(), 1L);
        repository.saveIfAbsent("it:idem:order-4", Duration.ofMinutes(1));
        store.save("it:idem:order-4", record, Duration.ofMinutes(1));

        repository.remove("it:idem:order-4");

        assertThat(store.find("it:idem:order-4")).isPresent();
    }

    /**
     * 快照必须随 TTL 自动过期，否则响应体会在 Redis 里无限堆积。
     */
    @Test
    void shouldExpireResponseRecord() throws InterruptedException {
        RedissonIdempotentRecordStore store = new RedissonIdempotentRecordStore(redissonClient);
        store.save("it:idem:order-5",
                new IdempotentRecord(200, "text/plain", "ok".getBytes(StandardCharsets.UTF_8), Map.of(), 1L),
                Duration.ofMillis(300));

        Thread.sleep(700);

        assertThat(store.find("it:idem:order-5")).isEmpty();
    }
}
