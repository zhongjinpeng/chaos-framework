package com.chaos.benchmarks;

import com.chaos.benchmarks.MicroBenchmarkRunner.BenchmarkMetric;
import com.chaos.core.ratelimit.RateLimitContext;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.core.resilience.ResiliencePolicy;
import com.chaos.core.resilience.SlidingWindowCircuitBreaker;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import com.chaos.mybatis.datascope.ChaosDataPermissionHandler;
import com.chaos.mybatis.datascope.DataScopeCondition;
import com.chaos.mybatis.id.SnowflakeIdGenerator;
import com.chaos.mybatis.tenant.ChaosTenantLineHandler;
import com.chaos.redis.cache.TwoLevelCache;
import com.chaos.redis.serializer.SafeJacksonRedisSerializer;
import com.chaos.security.api.access.AbacAuthorizationPolicy;
import com.chaos.security.api.access.AccessSubject;
import com.chaos.security.api.access.AttributeCondition;
import com.chaos.security.api.access.AttributeReference;
import com.chaos.security.api.access.AuthorizationAction;
import com.chaos.security.api.access.AuthorizationManager;
import com.chaos.security.api.access.AuthorizationManagerBuilder;
import com.chaos.security.api.access.AuthorizationRequest;
import com.chaos.security.api.access.AuthorizationResource;
import com.chaos.security.api.datascope.DataScopeContext;
import com.chaos.trace.TraceBaggage;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.sf.jsqlparser.schema.Table;
import org.springframework.cache.concurrent.ConcurrentMapCache;

/**
 * Chaos 框架核心热路径基准压测套件。
 *
 * <p>覆盖雪花算法 ID 生成、滑动窗口断路器并发吞吐、内存滑动窗口限流器、两级缓存 L1 命中与单飞防击穿、
 * 安全 JSON 缓存序列化往返、多租户/数据权限 SQL AST 生成、W3C {@link TraceBaggage} 解析序列化
 * 以及 RBAC/ABAC {@link AuthorizationManager} 授权决策八大核心路径。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ChaosFrameworkBenchmarkSuite {

    private static volatile Object blackhole;

    private ChaosFrameworkBenchmarkSuite() {
    }

    /**
     * 用于序列化基准压测的典型业务订单快照 Record。
     *
     * @param id 订单 ID
     * @param orderNo 订单号
     * @param tenantId 租户 ID
     * @param amount 订单金额
     * @param createdAt 创建时间
     * @author Michael
     * @since 1.0.0
     */
    public record OrderCachePayload(
            Long id,
            String orderNo,
            String tenantId,
            BigDecimal amount,
            Instant createdAt
    ) {
    }

    /**
     * 执行全部核心组件基准测试并返回汇总指标列表。
     *
     * @return 八大热路径基准指标列表
     */
    public static List<BenchmarkMetric> runAll() {
        List<BenchmarkMetric> metrics = new ArrayList<>();

        // 1. SnowflakeIdGenerator 并发 ID 生成吞吐
        SnowflakeIdGenerator snowflake = new SnowflakeIdGenerator(1L, 1L);
        metrics.add(MicroBenchmarkRunner.run(
                "SnowflakeIdGenerator.nextId (4T)",
                4,
                10_000,
                50_000,
                i -> blackhole = snowflake.nextId(null)));

        // 2. SlidingWindowCircuitBreaker 并发获取许可与成功记录
        SlidingWindowCircuitBreaker breaker = new SlidingWindowCircuitBreaker(
                "order-rpc", ResiliencePolicy.defaults());
        metrics.add(MicroBenchmarkRunner.run(
                "SlidingWindowCircuitBreaker.acquire+onSuccess (4T)",
                4,
                10_000,
                50_000,
                i -> {
                    if (breaker.tryAcquirePermission()) {
                        breaker.onSuccess();
                    }
                }));

        // 3. InMemoryRateLimiter 多键滑动窗口限流判定
        InMemoryRateLimiter limiter = new InMemoryRateLimiter(4096);
        RateLimitContext[] contexts = new RateLimitContext[64];
        for (int k = 0; k < contexts.length; k++) {
            contexts[k] = new RateLimitContext("bench:key:" + k, 100_000);
        }
        metrics.add(MicroBenchmarkRunner.run(
                "InMemoryRateLimiter.tryAcquire (4T, 64 keys)",
                4,
                10_000,
                40_000,
                i -> blackhole = limiter.tryAcquire(contexts[i & 63])));

        // 4. TwoLevelCache 本地 Caffeine L1 命中路径吞吐
        ConcurrentMapCache l2Backing = new ConcurrentMapCache("orders-l2");
        TwoLevelCache twoLevelCache = new TwoLevelCache(
                "orders", l2Backing, 10_000, Duration.ofMinutes(5), true, true);
        for (int k = 0; k < 256; k++) {
            twoLevelCache.put("order:" + k, "val-" + k);
        }
        metrics.add(MicroBenchmarkRunner.run(
                "TwoLevelCache.get L1 Hit (4T, 256 keys)",
                4,
                10_000,
                50_000,
                i -> blackhole = twoLevelCache.get("order:" + (i & 255), String.class)));

        // 5. SafeJacksonRedisSerializer Java Record 序列化 + 反序列化往返
        SafeJacksonRedisSerializer serializer = new SafeJacksonRedisSerializer();
        OrderCachePayload sample = new OrderCachePayload(
                90001L, "ORD-20261204-0001", "tenant-acme", new BigDecimal("299.90"), Instant.parse("2026-05-25T08:00:00Z"));
        metrics.add(MicroBenchmarkRunner.run(
                "SafeJacksonRedisSerializer.roundTrip (4T, Record)",
                4,
                5_000,
                20_000,
                i -> {
                    byte[] bytes = serializer.serialize(sample);
                    blackhole = serializer.deserialize(bytes);
                }));

        // 6. MyBatis 多租户 + 数据权限 SQL AST 条件构造
        ChaosMybatisProperties mybatisProps = new ChaosMybatisProperties();
        ChaosTenantLineHandler tenantHandler = new ChaosTenantLineHandler(() -> "tenant_bench_01", mybatisProps);
        DataScopeCondition scopeCondition = new DataScopeCondition(List.of(
                DataScopeCondition.Rule.eq("dept_id", "D100"),
                DataScopeCondition.Rule.in("region_code", List.of("CN-EAST", "CN-SOUTH"))));
        ChaosDataPermissionHandler dataScopeHandler = new ChaosDataPermissionHandler(
                req -> Optional.of(scopeCondition), mybatisProps);
        Table orderTable = new Table("biz_order");
        metrics.add(MicroBenchmarkRunner.run(
                "TenantLine + DataPermission AST Rewrite (4T)",
                4,
                5_000,
                25_000,
                i -> {
                    DataScopeContext.push("order");
                    try {
                        blackhole = tenantHandler.getTenantId();
                        blackhole = dataScopeHandler.getSqlSegment(orderTable, null, "OrderMapper.selectPage");
                    } finally {
                        DataScopeContext.pop();
                    }
                }));

        // 7. W3C TraceBaggage.parse + headerValue 解析与规范化往返
        String baggageHeader = "tenant=tenant-acme,region=cn-east-1;p=1,channel=mobile-app,gray=canary-v2";
        metrics.add(MicroBenchmarkRunner.run(
                "TraceBaggage.parse + headerValue (4T)",
                4,
                10_000,
                40_000,
                i -> {
                    TraceBaggage baggage = TraceBaggage.parse(baggageHeader);
                    blackhole = baggage.headerValue();
                }));

        // 8. RBAC + ABAC AuthorizationManager 复合策略决策
        AuthorizationManager authorizationManager = AuthorizationManagerBuilder.create()
                .policyGroupId("bench-access")
                .adminRoles(Set.of("super-admin"))
                .roleHierarchy(Map.of("order-manager", Set.of("order-operator")))
                .wildcardPermissionEnabled(true)
                .policies(List.of(
                        AbacAuthorizationPolicy.deny(
                                "deny-cross-tenant",
                                Set.of(AuthorizationAction.ANY),
                                List.of(AttributeCondition.notEq(
                                        AttributeReference.resource("tenantId"),
                                        AttributeReference.subject("tenantId")))),
                        AbacAuthorizationPolicy.deny(
                                "deny-large-order",
                                Set.of(AuthorizationAction.of("order:create")),
                                List.of(AttributeCondition.gt(
                                        AttributeReference.resource("amount"), "100000")))))
                .build();
        AccessSubject operatorSubject = new AccessSubject(
                "10001",
                "operator01",
                "tenant-a",
                Set.of("order-manager"),
                Set.of("order:*"),
                Map.of("department", "trade"));
        AuthorizationRequest allowRequest = AuthorizationRequest.of(
                operatorSubject,
                "order:create",
                AuthorizationResource.of("order", "ORD-1", Map.of("tenantId", "tenant-a", "amount", 1999)),
                Map.of("clientIp", "10.0.1.8"));
        AuthorizationRequest denyRequest = AuthorizationRequest.of(
                operatorSubject,
                "order:create",
                AuthorizationResource.of("order", "ORD-2", Map.of("tenantId", "tenant-a", "amount", 250000)),
                Map.of("clientIp", "10.0.1.8"));
        metrics.add(MicroBenchmarkRunner.run(
                "AuthorizationManager RBAC+ABAC decide (4T)",
                4,
                10_000,
                40_000,
                i -> blackhole = authorizationManager.decide((i & 1) == 0 ? allowRequest : denyRequest)));

        return List.copyOf(metrics);
    }

    /**
     * 验证高并发热点 key 失效瞬间，{@link TwoLevelCache} 按 key 单飞（Single-Flight）仅触发一次回源加载且无死锁。
     *
     * @param concurrentCallers 并发抢占同一冷 key 的线程数
     * @return 实际触发底层 loader 的次数（预期严格为 1）
     */
    public static int verifySingleFlightStampedeProtection(int concurrentCallers) {
        ConcurrentMapCache emptyL2 = new ConcurrentMapCache("stampede-l2");
        TwoLevelCache cache = new TwoLevelCache(
                "stampede", emptyL2, 1024, Duration.ofMinutes(5), true, true);
        AtomicInteger loaderInvocations = new AtomicInteger();
        MicroBenchmarkRunner.run(
                "TwoLevelCache.singleFlight cold-miss verification",
                concurrentCallers,
                0,
                1,
                1,
                i -> blackhole = cache.get("cold-hot-key", () -> {
                    loaderInvocations.incrementAndGet();
                    Thread.sleep(15L);
                    return "loaded-once";
                }));
        return loaderInvocations.get();
    }

    /**
     * 将指标列表渲染为标准 Markdown 表格。
     *
     * @param metrics 基准测试指标列表
     * @return Markdown 报告文本
     */
    public static String renderMarkdownReport(List<BenchmarkMetric> metrics) {
        StringBuilder md = new StringBuilder();
        md.append("| 组件与热路径场景 | 并发线程 | 总采样次数 | 吞吐量 (ops/s) | P50 延迟 (μs) | P95 延迟 (μs) | P99 延迟 (μs) | 每次分配 (Bytes) |\n");
        md.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |\n");
        for (BenchmarkMetric metric : metrics) {
            md.append(metric.toMarkdownRow()).append('\n');
        }
        return md.toString();
    }

    /**
     * 读取黑洞引用（防止编译器消除无副作用读取）。
     *
     * @return 最近一次写入的基准对象
     */
    public static Object lastBlackhole() {
        return blackhole;
    }
}
