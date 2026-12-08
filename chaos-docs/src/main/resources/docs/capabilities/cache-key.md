# 缓存 key 策略与两级缓存（chaos-redis）

> 仓库中不存在独立的 `chaos-cache` 模块。缓存 key 策略接口 `CacheKeyStrategy`、多租户隔离实现 `TenantAwareCacheKeyStrategy`、Caffeine L1 + Redis L2 两级缓存、事务缓存同步器 `TransactionalCacheSynchronizer` 以及 `CacheAsideTemplate` **全部位于 `chaos-redis`**（包 `com.chaos.redis.key`、`com.chaos.redis.cache`）。

## 组成

| 类型 | 位置 | 说明 |
| --- | --- | --- |
| `CacheKeyStrategy` | `chaos-redis`（`com.chaos.redis.key`） | 缓存 key 拼装契约 |
| `DefaultCacheKeyStrategy` | `chaos-redis`（`com.chaos.redis.key`） | 基础 `namespace:key` 拼接 |
| `PrefixedCacheKeyStrategy` | `chaos-redis`（`com.chaos.redis.key`） | 在委托策略结果前叠加 `chaos.redis.key-prefix` |
| `TenantAwareCacheKeyStrategy` | `chaos-redis`（`com.chaos.redis.key`） | **默认启用**：按当前 `TenantContext` / `RequestContext` 自动注入租户作用域段（`global-cache-names` 白名单中的公共缓存除外） |
| `TwoLevelCacheManager` / `TwoLevelCache` | `chaos-redis`（`com.chaos.redis.cache`） | Caffeine（L1）+ Redis（L2）两级 `CacheManager`，支持租户隔离、空值独立短 TTL、L2 防雪崩随机抖动、按 key 单飞防击穿及 Pub/Sub 跨实例 L1 失效广播 |
| `TransactionalCacheSynchronizer` | `chaos-redis`（`com.chaos.redis.cache`） | 绑定 Spring 事务同步：在活跃数据库事务内更新/驱逐缓存时，延迟至 `afterCommit` 广播失效，事务回滚时清理本地脏缓存 |
| `RedisTwoLevelCacheInvalidationBridge` | `chaos-redis`（`com.chaos.redis.cache`） | 基于 `StringRedisTemplate` 与 `MessageListener` 的跨实例 L1 失效广播与本实例自回声过滤 |
| `CacheAsideTemplate` | `chaos-redis`（`com.chaos.redis.cache`） | 显式编程式 Cache-Aside 回源加载、空值保护与写后失效模板 |

## 配置

引入 `chaos-redis-starter` 后：

1. 默认开启 `chaos.redis.tenant-isolation-enabled=true`，自动注册 `TenantAwareCacheKeyStrategy`（叠加 `chaos.redis.key-prefix`），并通过 `chaosRedisCachePrefixCustomizer` 同步作用于 Spring Cache `RedisCacheManager`；
2. 容器内存在 `CacheManager` 时由 `ChaosRedisCacheAsideAutoConfiguration` 自动注册 `CacheAsideTemplate`；
3. 开启 `chaos.redis.two-level-cache.enabled=true` 时自动激活 Spring `@EnableCaching`、注册 `TwoLevelCacheManager` 与 `TransactionalCacheSynchronizer`：

```yaml
chaos:
  redis:
    key-prefix: ${spring.application.name}
    tenant-isolation-enabled: true
    # 不区分租户的全局共享缓存命名空间（如系统公共字典、行政区划）
    global-cache-names:
      - public-dicts
    two-level-cache:
      enabled: true
      l1-max-size: 10000
      l1-ttl: 5m
      l2-ttl: 30m
      l2-ttl-jitter-factor: 0.1       # ±10% 随机过期时间抖动（范围 0.0 ~ 0.5），防止大批量 key 同秒失效引发缓存雪崩
      cache-null-values: true
      null-value-ttl: 30s             # 空值占位符独立短 TTL（默认 30s），避免长 l2-ttl 导致后续新增数据长时间不可见
      single-flight: true             # 按 key 分段单飞加载防热点击穿
      broadcast-invalidation: true    # Redis Pub/Sub 跨实例 L1 本地缓存失效广播
      invalidation-topic: "chaos:cache:invalidation"
```

## 示例

```java
// 1. 显式使用 CacheKeyStrategy 或 CacheAsideTemplate（自动包含应用前缀与当前租户隔离段）
String key = cacheKeyStrategy.build("orders", orderId);
OrderSummary summary = cacheAsideTemplate.getOrLoad("orders", orderId, () -> loadFromDb(orderId));

// 2. 配合 Spring Cache 注解与数据库事务（TransactionalCacheSynchronizer 自动在事务提交后执行 L2 失效与跨实例 L1 广播）
@Transactional(rollbackFor = Exception.class)
@CacheEvict(cacheNames = "orders", key = "#command.orderId()")
public void updateOrder(UpdateOrderCommand command) {
    orderMapper.updateById(entity);
}
```

## 可观测与扩展点

- **命中率指标**：`TwoLevelCache` 自动上报 `chaos.cache.gets{cache=<name>, outcome=l1_hit|l2_hit|miss}`，详见 [治理指标](metrics.md)。
- 注册自定义 `CacheKeyStrategy` Bean 可覆盖默认键拼装策略；注册自定义 `CacheManager` Bean 时，`TwoLevelCacheManager` 自动让位。
