# chaos-benchmarks

## 职责

框架内部核心热路径并发微基准压测模块（仅用于性能回归验证，不发布至公共 Maven 仓库）。

覆盖场景：

1. `SnowflakeIdGenerator.nextId` 雪花算法并发发号吞吐与尾延迟；
2. `SlidingWindowCircuitBreaker` 滑动窗口断路器许可获取与状态更新（零堆内存分配验证）；
3. `InMemoryRateLimiter` 多键滑动窗口限流吞吐；
4. `TwoLevelCache` Caffeine L1 命中吞吐及冷热点 Key 按键单飞（Single-Flight）防击穿并发校验；
5. `SafeJacksonRedisSerializer` Java `record` + `java.time` 安全序列化往返；
6. `ChaosTenantLineHandler` + `ChaosDataPermissionHandler` 多租户与数据权限 SQL AST 改写延迟。

## 运行

```bash
./mvnw -B -pl chaos-benchmarks -am test
```

基准随单元测试执行（`ChaosFrameworkBenchmarkSuiteTest`），结果写入 `chaos-benchmarks/target/benchmark-results.md`；
测试只断言吞吐下限与单飞回源次数，不因机器性能波动失败。

## 参考数据

2026-12-05 在 4 核 / 3GB 环境、与其他模块并行构建时测得（4 线程）：

| 场景 | 吞吐量 (ops/s) | P50 (μs) | P99 (μs) | 每次分配 (Bytes) |
| --- | ---: | ---: | ---: | ---: |
| `SnowflakeIdGenerator.nextId` | 3,787,995 | 0.04 | 0.75 | 24 |
| `SlidingWindowCircuitBreaker.acquire+onSuccess` | 8,032,016 | 0.04 | 1.05 | 0 |
| `InMemoryRateLimiter.tryAcquire`（64 keys） | 4,209,281 | 0.13 | 3.51 | 24 |
| `TwoLevelCache.get` L1 命中（256 keys） | 8,435,980 | 0.13 | 3.47 | 54 |
| `SafeJacksonRedisSerializer` 往返（record） | 146,830 | 7.77 | 277.09 | 7,074 |
| 租户行 + 数据权限 SQL 改写 | 299,325 | 1.50 | 68.45 | 4,422 |

## 适用范围

- 使用自研计时器（`MicroBenchmarkRunner`），不是 JMH，没有 fork 隔离，绝对值受机器与并行负载影响，只用于同一环境下的回归对比。
- 只覆盖框架内部热路径，不代表接口吞吐、GC 与连接池表现；服务级性能需对业务服务单独压测。
