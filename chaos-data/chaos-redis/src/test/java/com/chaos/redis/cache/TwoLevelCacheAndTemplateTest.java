package com.chaos.redis.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.context.RequestContext;
import com.chaos.core.metrics.ChaosMetrics;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@link TwoLevelCache}、{@link TwoLevelCacheManager} 与 {@link CacheAsideTemplate} 单元测试。
 */
class TwoLevelCacheAndTemplateTest {

    @AfterEach
    void tearDown() {
        RequestContext.clear();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void shouldHitL1FallbackL2AndPropagateWritesAndEvictions() {
        ConcurrentMapCacheManager l2Manager = new ConcurrentMapCacheManager("orders");
        TwoLevelCacheManager manager = new TwoLevelCacheManager(
                l2Manager, 100, Duration.ofMinutes(5), true, true);
        Cache twoLevel = manager.getCache("orders");
        assertThat(twoLevel).isNotNull();
        assertThat(manager.getCacheNames()).containsExactly("orders");
        assertThat(manager.getCache(" ")).isNull();

        Cache l2 = l2Manager.getCache("orders");
        l2.put("k1", "from-l2");

        // L1 未命中时从 L2 回源并回填 L1
        assertThat(twoLevel.get("k1", String.class)).isEqualTo("from-l2");
        l2.evict("k1");
        assertThat(twoLevel.get("k1", String.class)).isEqualTo("from-l2");

        // 写、putIfAbsent、evictIfPresent 与 clear 同步作用于两级
        twoLevel.put("k2", "v2");
        assertThat(l2.get("k2", String.class)).isEqualTo("v2");
        assertThat(twoLevel.putIfAbsent("k2", "other").get()).isEqualTo("v2");
        assertThat(twoLevel.putIfAbsent("k3", "v3")).isNull();
        assertThat(l2.get("k3", String.class)).isEqualTo("v3");

        assertThat(twoLevel.evictIfPresent("k3")).isTrue();
        assertThat(twoLevel.evictIfPresent("k3")).isFalse();
        assertThat(l2.get("k3")).isNull();

        twoLevel.clear();
        assertThat(twoLevel.get("k2")).isNull();
        assertThat(l2.get("k2")).isNull();
    }

    @Test
    void shouldPreventCachePenetrationAndStampede() throws Exception {
        ConcurrentMapCacheManager l2Manager = new ConcurrentMapCacheManager("users");
        TwoLevelCacheManager manager = new TwoLevelCacheManager(
                l2Manager, 100, Duration.ofMinutes(5), true, true);
        CacheAsideTemplate template = new CacheAsideTemplate(manager);

        AtomicInteger missingLoads = new AtomicInteger();
        assertThat((String) template.getOrLoad("users", "missing-id", () -> {
            missingLoads.incrementAndGet();
            return null;
        })).isNull();
        assertThat((String) template.getOrLoad("users", "missing-id", () -> {
            missingLoads.incrementAndGet();
            return null;
        })).isNull();
        assertThat(missingLoads.get()).isEqualTo(1);

        AtomicInteger stampedeLoads = new AtomicInteger();
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new ArrayList<>();
            Callable<String> task = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return template.getOrLoad("users", "hot-key", () -> {
                    Thread.sleep(30);
                    stampedeLoads.incrementAndGet();
                    return "hot-value";
                });
            };
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(task));
            }
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            for (Future<String> future : futures) {
                assertThat(future.get(5, TimeUnit.SECONDS)).isEqualTo("hot-value");
            }
            assertThat(stampedeLoads.get()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        template.evict("users", "hot-key");
        assertThat(manager.getCache("users").get("hot-key")).isNull();
        template.clear("users");
        assertThatThrownBy(() -> template.getOrLoad(" ", "k", () -> "v"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldSupportNullValuesDisabledAndWrapLoaderExceptions() {
        ConcurrentMapCacheManager l2Manager = new ConcurrentMapCacheManager("items");
        TwoLevelCacheManager noNullManager = new TwoLevelCacheManager(
                l2Manager, 10, Duration.ofMinutes(1), false, false);
        Cache cache = noNullManager.getCache("items");

        AtomicInteger loads = new AtomicInteger();
        Callable<String> absentLoader = () -> {
            loads.incrementAndGet();
            return null;
        };
        assertThat(cache.get("absent", absentLoader)).isNull();
        assertThat(cache.get("absent", absentLoader)).isNull();
        assertThat(loads.get()).isEqualTo(2);

        cache.put("num", 123);
        assertThatThrownBy(() -> cache.get("num", String.class)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cache.get("boom", () -> {
            throw new IllegalStateException("db error");
        })).isInstanceOf(Cache.ValueRetrievalException.class);
    }

    @Test
    void shouldBroadcastAndApplyCrossInstanceL1InvalidationsAndSkipSelfEcho() {
        ConcurrentMapCacheManager sharedL2 = new ConcurrentMapCacheManager("orders");
        List<TwoLevelCacheInvalidationMessage> bus = new ArrayList<>();

        TwoLevelCacheManager nodeA = new TwoLevelCacheManager(
                sharedL2, 100, Duration.ofMinutes(5), true, true, "node-a", bus::add, null);
        TwoLevelCacheManager nodeB = new TwoLevelCacheManager(
                sharedL2, 100, Duration.ofMinutes(5), true, true, "node-b", TwoLevelCacheInvalidator.noop(), null);

        Cache cacheA = nodeA.getCache("orders");
        Cache cacheB = nodeB.getCache("orders");

        // 两个节点都预热 L1（包含普通 key 与自定义对象 key）
        record CustomKey(String code) {
        }
        CustomKey customKey = new CustomKey("k-custom");
        sharedL2.getCache("orders").put("k1", "v1-old");
        sharedL2.getCache("orders").put(100L, "long-old");
        sharedL2.getCache("orders").put(customKey, "custom-old");
        assertThat(cacheA.get("k1", String.class)).isEqualTo("v1-old");
        assertThat(cacheB.get("k1", String.class)).isEqualTo("v1-old");
        assertThat(cacheB.get(100L, String.class)).isEqualTo("long-old");
        assertThat(cacheB.get(customKey, String.class)).isEqualTo("custom-old");

        // nodeA 写入新值 -> L2 已更新，且 nodeA 自身回声被忽略，nodeB 收到广播后淘汰 L1 并从 L2 读到新值
        cacheA.put("k1", "v1-new");
        cacheA.put(100L, "long-new");
        cacheA.put(customKey, "custom-new");
        assertThat(bus).hasSize(3);
        bus.forEach(msg -> {
            String raw = msg.encode();
            TwoLevelCacheInvalidationMessage decoded = TwoLevelCacheInvalidationMessage.decode(raw).orElseThrow();
            nodeA.handleInvalidation(decoded);
            nodeB.handleInvalidation(decoded);
        });
        assertThat(cacheA.get("k1", String.class)).isEqualTo("v1-new");
        assertThat(cacheB.get("k1", String.class)).isEqualTo("v1-new");
        assertThat(cacheB.get(100L, String.class)).isEqualTo("long-new");
        assertThat(cacheB.get(customKey, String.class)).isEqualTo("custom-new");

        // clear 广播清空其他节点整个 cache 的 L1
        bus.clear();
        cacheA.clear();
        assertThat(bus).hasSize(1);
        TwoLevelCacheInvalidationMessage clearMsg =
                TwoLevelCacheInvalidationMessage.decode(bus.get(0).encode()).orElseThrow();
        nodeB.handleInvalidation(clearMsg);
        assertThat(((TwoLevelCache) cacheB).getNativeCache()).isNotNull();
        assertThat(cacheB.get("k1")).isNull();
    }

    @Test
    void shouldIsolateTenantsAcrossL1L2AndPubSubExceptGlobalWhitelist() {
        ConcurrentMapCacheManager sharedL2 = new ConcurrentMapCacheManager("orders", "sys_dict");
        List<TwoLevelCacheInvalidationMessage> bus = new ArrayList<>();

        TwoLevelCacheManager nodeA = new TwoLevelCacheManager(
                sharedL2,
                100,
                Duration.ofMinutes(5),
                Duration.ofSeconds(30),
                true,
                true,
                true,
                Set.of("sys_dict"),
                "node-a",
                bus::add,
                null);
        TwoLevelCacheManager nodeB = new TwoLevelCacheManager(
                sharedL2,
                100,
                Duration.ofMinutes(5),
                Duration.ofSeconds(30),
                true,
                true,
                true,
                Set.of("sys_dict"),
                "node-b",
                TwoLevelCacheInvalidator.noop(),
                null);

        Cache ordersA = nodeA.getCache("orders");
        Cache ordersB = nodeB.getCache("orders");
        Cache dictA = nodeA.getCache("sys_dict");
        Cache dictB = nodeB.getCache("sys_dict");

        // 租户 A 与租户 B 使用同一业务 key "order-1"，L1 与 L2 数据严格隔离
        RequestContext.setTenantId("tenant-a");
        ordersA.put("order-1", "alice-order");
        dictA.put("currency", "CNY");

        RequestContext.setTenantId("tenant-b");
        assertThat(ordersA.get("order-1")).isNull();
        assertThat(ordersB.get("order-1")).isNull();
        ordersA.put("order-1", "bob-order");
        assertThat(ordersB.get("order-1", String.class)).isEqualTo("bob-order");
        // 全局白名单缓存跨租户共享
        assertThat(dictB.get("currency", String.class)).isEqualTo("CNY");

        // 无租户调用无法伪造 "t:tenant-a:order-1" 越权读取租户 A 缓存
        RequestContext.clear();
        assertThat(ordersA.get("order-1")).isNull();
        assertThat(ordersA.get("t:tenant-a:order-1")).isNull();

        // 租户 A 预热 nodeB 的 L1，随后在 nodeA 淘汰租户 A 的 "order-1"，不应误伤租户 B 在 nodeB 的 L1
        RequestContext.setTenantId("tenant-a");
        assertThat(ordersB.get("order-1", String.class)).isEqualTo("alice-order");
        bus.clear();
        ordersA.evict("order-1");
        assertThat(bus).singleElement();
        bus.forEach(nodeB::handleInvalidation);
        assertThat(ordersB.get("order-1")).isNull();

        RequestContext.setTenantId("tenant-b");
        assertThat(ordersB.get("order-1", String.class)).isEqualTo("bob-order");
    }

    @Test
    void shouldDeferEvictAndPutUntilTransactionAfterCommitAndCleanDirtyPutOnRollback() {
        ConcurrentMapCacheManager sharedL2 = new ConcurrentMapCacheManager("orders");
        List<TwoLevelCacheInvalidationMessage> bus = new ArrayList<>();
        TwoLevelCacheManager manager = new TwoLevelCacheManager(
                sharedL2, 100, Duration.ofMinutes(5), true, true, "node-a", bus::add, null);
        Cache twoLevel = manager.getCache("orders");
        Cache rawL2 = sharedL2.getCache("orders");

        twoLevel.put("k1", "committed-v1");
        bus.clear();

        // 场景 1：事务内 put 新值但随后回滚 -> 共享 L1 与 L2 在提交前均不被脏写（杜绝并发线程脏读）
        TransactionSynchronizationManager.initSynchronization();
        try {
            twoLevel.put("k1", "dirty-uncommitted");
            assertThat(twoLevel.get("k1", String.class)).isEqualTo("committed-v1");
            assertThat(rawL2.get("k1", String.class)).isEqualTo("committed-v1");
            assertThat(bus).isEmpty();
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertThat(twoLevel.get("k1", String.class)).isEqualTo("committed-v1");
        assertThat(bus).isEmpty();

        // 场景 1b：事务内 put 新值并提交 -> afterCommit 后 L1/L2 与跨节点广播同步生效
        TransactionSynchronizationManager.initSynchronization();
        try {
            twoLevel.put("k1", "committed-v2");
            assertThat(twoLevel.get("k1", String.class)).isEqualTo("committed-v1");
            assertThat(bus).isEmpty();
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
                sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertThat(twoLevel.get("k1", String.class)).isEqualTo("committed-v2");
        assertThat(rawL2.get("k1", String.class)).isEqualTo("committed-v2");
        assertThat(bus).hasSize(1);
        bus.clear();

        // 场景 2：事务内 evict -> 本地 L1 立即失效，L2 删除与跨节点失效广播延迟到 afterCommit 执行
        TransactionSynchronizationManager.initSynchronization();
        try {
            twoLevel.evict("k1");
            // 提交前 L2 仍保留旧值，防止其他并发读线程在事务提交前把数据库旧值回填进缓存
            assertThat(rawL2.get("k1", String.class)).isEqualTo("committed-v2");
            assertThat(bus).isEmpty();
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
                sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertThat(rawL2.get("k1")).isNull();
        assertThat(twoLevel.get("k1")).isNull();
        assertThat(bus).hasSize(1);
    }

    @Test
    void shouldExpireNullPlaceholderEarlierThanNormalEntriesUsingNullValueTtl() {
        AtomicLong fakeNanos = new AtomicLong(1_000_000L);
        ConcurrentMapCache l2 = new ConcurrentMapCache("users", true);
        TwoLevelCache cache = new TwoLevelCache(
                "users",
                l2,
                100,
                Duration.ofMinutes(5),
                Duration.ofSeconds(30),
                true,
                true,
                true,
                "node-a",
                TwoLevelCacheInvalidator::noop,
                null,
                fakeNanos::get);

        cache.put("missing", null);
        cache.put("existing", "alice");
        // 移除 L2 以便精确观测本地 L1 过期行为
        l2.clear();

        assertThat(cache.get("missing")).isNotNull();
        assertThat(cache.get("missing").get()).isNull();
        assertThat(cache.get("existing", String.class)).isEqualTo("alice");

        // 推进 31 秒：空值占位（30s）必须过期，正常条目（5m）仍然命中
        fakeNanos.addAndGet(Duration.ofSeconds(31).toNanos());
        assertThat(cache.get("missing")).isNull();
        assertThat(cache.get("existing", String.class)).isEqualTo("alice");
    }

    @Test
    void shouldEncodeDecodeAllKeyTypesAndBridgeRedisPubSubMessages() {
        UUID uuid = UUID.randomUUID();
        List<Object> keys = List.of("str|pipe", 42L, 7, true, uuid);
        for (Object key : keys) {
            String wire = TwoLevelCacheInvalidationMessage.evict("origin-1", "users|ns", key).encode();
            TwoLevelCacheInvalidationMessage decoded = TwoLevelCacheInvalidationMessage.decode(wire).orElseThrow();
            assertThat(decoded.originId()).isEqualTo("origin-1");
            assertThat(decoded.cacheName()).isEqualTo("users|ns");
            assertThat(decoded.action()).isEqualTo(TwoLevelCacheInvalidationMessage.Action.EVICT);
            assertThat(decoded.key()).isEqualTo(key);
        }
        assertThat(TwoLevelCacheInvalidationMessage.decode(
                TwoLevelCacheInvalidationMessage.evict("o", "c", null).encode()).orElseThrow().key()).isNull();
        assertThat(TwoLevelCacheInvalidationMessage.decode("")).isEmpty();
        assertThat(TwoLevelCacheInvalidationMessage.decode("v2|o|E|Yw|S|Yw")).isEmpty();
        assertThat(TwoLevelCacheInvalidationMessage.decode("v1|o|Z|Yw|S|Yw")).isEmpty();
        assertThat(TwoLevelCacheInvalidationMessage.decode("v1|o|E|!!!|S|Yw")).isEmpty();

        List<String> sentTopics = new ArrayList<>();
        List<Object> sentPayloads = new ArrayList<>();
        AtomicInteger failOnSend = new AtomicInteger();
        StringRedisTemplate redisTemplate = new StringRedisTemplate() {
            @Override
            public Long convertAndSend(String channel, Object message) {
                if (failOnSend.get() > 0) {
                    throw new IllegalStateException("redis down");
                }
                sentTopics.add(channel);
                sentPayloads.add(message);
                return 1L;
            }
        };
        List<TwoLevelCacheInvalidationMessage> received = new ArrayList<>();
        RedisTwoLevelCacheInvalidationBridge bridge = new RedisTwoLevelCacheInvalidationBridge(
                redisTemplate, "order:chaos:cache:invalidation", received::add);
        assertThat(bridge.getTopic()).isEqualTo("order:chaos:cache:invalidation");

        TwoLevelCacheInvalidationMessage sample = TwoLevelCacheInvalidationMessage.evict("n1", "orders", 99L);
        bridge.publish(null);
        bridge.publish(sample);
        assertThat(sentTopics).containsExactly("order:chaos:cache:invalidation");
        assertThat(sentPayloads).containsExactly(sample.encode());

        byte[] bytes = sample.encode().getBytes(StandardCharsets.UTF_8);
        bridge.onMessage(new DefaultMessage("order:chaos:cache:invalidation".getBytes(StandardCharsets.UTF_8), bytes), null);
        bridge.onMessage(new DefaultMessage("t".getBytes(StandardCharsets.UTF_8), "bad".getBytes(StandardCharsets.UTF_8)), null);
        bridge.onMessage(null, null);
        assertThat(received).containsExactly(sample);

        // 发布异常与消费异常均不应外泄中断主流程
        failOnSend.set(1);
        bridge.publish(sample);

        RedisTwoLevelCacheInvalidationBridge failingConsumerBridge = new RedisTwoLevelCacheInvalidationBridge(
                redisTemplate, "topic-x", msg -> {
                    throw new IllegalStateException("consumer failed");
                });
        failingConsumerBridge.onMessage(new DefaultMessage("topic-x".getBytes(StandardCharsets.UTF_8), bytes), null);
    }

    /**
     * 含 ':' 的租户 ID 不得与其他租户的 key 拼出同一作用域 key。
     */
    @Test
    void tenantIdContainingColonShouldNotCollideWithOtherTenantKeys() {
        ConcurrentMapCache l2 = new ConcurrentMapCache("orders");
        TwoLevelCache cache = new TwoLevelCache("orders", l2, 100, Duration.ofMinutes(5), Duration.ofSeconds(30),
                true, true, true, "node-a", TwoLevelCacheInvalidator::noop, null);

        RequestContext.setTenantId("a:b");
        cache.put("c", "tenant-a:b-value");
        RequestContext.setTenantId("a");
        assertThat(cache.get("b:c")).isNull();
        cache.put("b:c", "tenant-a-value");
        RequestContext.setTenantId("a:b");
        assertThat(cache.get("c", String.class)).isEqualTo("tenant-a:b-value");
        assertThat(l2.getNativeCache()).containsOnlyKeys("t:a%3Ab:c", "t:a:b:c");

        // 不含 '%'、':' 的租户 ID 保持原有 key 格式
        RequestContext.setTenantId("tenant-x");
        cache.put("k", "v");
        assertThat(l2.getNativeCache()).containsKey("t:tenant-x:k");
    }

    /**
     * 回源加载期间 key 被并发写入方淘汰时，不得把加载到的旧值回填进 L2/L1。
     */
    @Test
    void concurrentEvictDuringLoadShouldPreventStalePopulate() {
        for (boolean singleFlight : new boolean[] {true, false}) {
            ConcurrentMapCache l2 = new ConcurrentMapCache("orders");
            TwoLevelCache cache = new TwoLevelCache("orders", l2, 100, Duration.ofMinutes(5), true, singleFlight,
                    "node-a", TwoLevelCacheInvalidator::noop, null);

            String loaded = cache.get("order-1", () -> {
                // 模拟加载读到旧值后，写入方更新数据库并淘汰缓存
                cache.evict("order-1");
                return "stale";
            });

            assertThat(loaded).isEqualTo("stale");
            assertThat(l2.get("order-1")).isNull();
            assertThat(cache.get("order-1")).isNull();
            assertThat(cache.get("order-1", () -> "fresh")).isEqualTo("fresh");
            assertThat(cache.get("order-1", String.class)).isEqualTo("fresh");
        }
    }

    /**
     * 远端失效广播晚于本地回源开始时同样放弃回填；读取 L2 后被并发淘汰时不回填 L1。
     */
    @Test
    void remoteInvalidationDuringLoadShouldPreventStaleL1Populate() {
        ConcurrentMapCache l2 = new ConcurrentMapCache("orders");
        TwoLevelCache cache = new TwoLevelCache("orders", l2, 100, Duration.ofMinutes(5), true, true,
                "node-a", TwoLevelCacheInvalidator::noop, null);

        cache.get("k", () -> {
            cache.evictLocal("k");
            return "stale";
        });
        assertThat(l2.get("k")).isNull();

        record CustomKey(String code) {
        }
        CustomKey custom = new CustomKey("x");
        cache.get(custom, () -> {
            cache.evictLocal(new TwoLevelCacheInvalidationMessage.OpaqueKey(String.valueOf(custom)));
            return "stale";
        });
        assertThat(l2.get(custom)).isNull();

        cache.get("all", () -> {
            cache.clearLocal();
            return "stale";
        });
        assertThat(l2.get("all")).isNull();
    }

    /**
     * 自定义对象 key 的远端淘汰通过索引精确命中，L1 中同文本的多个 key 都会被淘汰，其他 key 不受影响。
     */
    @Test
    void opaqueKeyEvictionShouldUseIndexAndSurviveReplacement() {
        ConcurrentMapCache l2 = new ConcurrentMapCache("orders");
        TwoLevelCache cache = new TwoLevelCache("orders", l2, 1000, Duration.ofMinutes(5), true, false,
                "node-a", TwoLevelCacheInvalidator::noop, null);
        record CustomKey(String code) {
        }
        for (int i = 0; i < 200; i++) {
            cache.put(new CustomKey("k" + i), "v" + i);
        }
        cache.put(new CustomKey("k7"), "v7-replaced");
        cache.evict(new CustomKey("k8"));

        cache.evictLocal(new TwoLevelCacheInvalidationMessage.OpaqueKey(String.valueOf(new CustomKey("k7"))));
        l2.evict(new CustomKey("k7"));

        @SuppressWarnings("unchecked")
        com.github.benmanes.caffeine.cache.Cache<Object, Object> l1 =
                (com.github.benmanes.caffeine.cache.Cache<Object, Object>) cache.getNativeCache();
        assertThat(l1.getIfPresent(new CustomKey("k7"))).isNull();
        assertThat(l1.getIfPresent(new CustomKey("k6"))).isEqualTo("v6");
        assertThat(cache.get(new CustomKey("k7"))).isNull();
    }

    /**
     * 广播发布失败与（重新）订阅成功时执行本地 L1 自愈清空。
     */
    @Test
    void bridgeShouldResyncLocalL1OnPublishFailureAndResubscribe() {
        ConcurrentMapCacheManager sharedL2 = new ConcurrentMapCacheManager("orders");
        TwoLevelCacheManager manager = new TwoLevelCacheManager(
                sharedL2, 100, Duration.ofMinutes(5), true, true, "node-a", TwoLevelCacheInvalidator.noop(), null);
        Cache orders = manager.getCache("orders");
        AtomicInteger failOnSend = new AtomicInteger();
        StringRedisTemplate redisTemplate = new StringRedisTemplate() {
            @Override
            public Long convertAndSend(String channel, Object message) {
                if (failOnSend.get() > 0) {
                    throw new IllegalStateException("redis down");
                }
                return 1L;
            }
        };
        RedisTwoLevelCacheInvalidationBridge bridge = new RedisTwoLevelCacheInvalidationBridge(
                redisTemplate, "cache-topic", manager::handleInvalidation, manager::clearLocalCaches);
        manager.setInvalidator(bridge);
        @SuppressWarnings("unchecked")
        com.github.benmanes.caffeine.cache.Cache<Object, Object> l1 =
                (com.github.benmanes.caffeine.cache.Cache<Object, Object>) orders.getNativeCache();

        orders.put("k1", "v1");
        orders.put("k2", "v2");
        assertThat(l1.getIfPresent("k2")).isEqualTo("v2");

        // 其他实例修改了 L2，但失效广播因订阅断开而丢失；重新订阅时清空 L1
        sharedL2.getCache("orders").put("k2", "v2-remote");
        bridge.onChannelSubscribed("other-topic".getBytes(StandardCharsets.UTF_8), 1);
        assertThat(orders.get("k2", String.class)).isEqualTo("v2");
        bridge.onChannelSubscribed("cache-topic".getBytes(StandardCharsets.UTF_8), 1);
        assertThat(l1.getIfPresent("k2")).isNull();
        assertThat(orders.get("k2", String.class)).isEqualTo("v2-remote");

        // 发布失败时同样清空本地 L1
        assertThat(l1.getIfPresent("k1")).isNull();
        assertThat(orders.get("k1", String.class)).isEqualTo("v1");
        failOnSend.set(1);
        orders.put("k3", "v3");
        assertThat(l1.getIfPresent("k1")).isNull();
        assertThat(l1.getIfPresent("k3")).isNull();
        assertThat(orders.get("k3", String.class)).isEqualTo("v3");
    }

    @Test
    void shouldRecordL1HitL2HitAndMiss() {
        List<String> outcomes = new ArrayList<>();
        ChaosMetrics metrics = (name, tags) -> outcomes.add(name + ":" + tags[1] + ":" + tags[3]);
        ConcurrentMapCache l2 = new ConcurrentMapCache("orders");
        l2.put("from-l2", "v2");
        TwoLevelCache cache = new TwoLevelCache("orders", l2, 100, Duration.ofMinutes(5), true, true,
                "node-a", TwoLevelCacheInvalidator::noop, metrics);

        cache.get("absent");
        cache.get("from-l2");
        cache.get("from-l2");

        assertThat(outcomes).containsExactly(
                "chaos.cache.gets:orders:miss",
                "chaos.cache.gets:orders:l2_hit",
                "chaos.cache.gets:orders:l1_hit");
    }
}
