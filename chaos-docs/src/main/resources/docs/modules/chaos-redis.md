# chaos-redis

## 职责

> 相关能力：[缓存 key 与两级缓存](../capabilities/cache-key.md)（`redis.key` 与 `redis.cache`）· [服务端推送](../capabilities/server-push.md)（`redis.push.RedisPushRelay` 与 `RedisPushTicketStore`）· [业务单号](../capabilities/business-number.md)（`redis.number.RedisSequenceStore`）；两级缓存命中率指标 `chaos.cache.gets` 见 [治理指标](../capabilities/metrics.md)

基于 Redisson 的基础设施实现：分布式锁、幂等存储、集群限流、布隆过滤器、延迟队列、Lua 执行、多租户隔离缓存 key 策略及两级缓存。锁、幂等、限流的**接口**位于 `chaos-core`，缓存 key 契约 `CacheKeyStrategy` 直接位于本模块 `com.chaos.redis.key`（不存在独立的 `chaos-lock`、`chaos-idempotent`、`chaos-cache` 模块）。

| 接口（模块） | Redis 实现 |
| --- | --- |
| `com.chaos.core.lock.DistributedLock`（chaos-core） | `RedissonDistributedLock` |
| `com.chaos.core.idempotent.IdempotentRepository`（chaos-core） | `RedissonIdempotentRepository`（支持 `acquire` 与 Lua 比较后删除 `release(key, ownerToken)`） |
| `com.chaos.core.idempotent.IdempotentRecordStore`（chaos-core） | `RedissonIdempotentRecordStore` |
| `com.chaos.core.ratelimit.RateLimiter`（chaos-core） | `RedissonRateLimiter` |
| `com.chaos.redis.key.CacheKeyStrategy`（chaos-redis） | 默认 `TenantAwareCacheKeyStrategy`（`chaos.redis.tenant-isolation-enabled=true`）；关闭租户隔离时回退 `PrefixedCacheKeyStrategy` |
| Spring `CacheManager` / 显式缓存模板 | `TwoLevelCacheManager` / `TwoLevelCache`（Caffeine L1 + Redis L2，含租户隔离、空值短 TTL、L2 防雪崩抖动、`TransactionalCacheSynchronizer` 与 Pub/Sub 跨实例 L1 广播失效）与 `CacheAsideTemplate` |
| `com.chaos.core.push.PushRelay` / `PushTicketStore`（chaos-core） | `RedisPushRelay`、`RedisPushTicketStore` |
| `com.chaos.core.number.SequenceStore`（chaos-core） | `RedisSequenceStore` |
| `JwtRevocationService`（chaos-security-api） | **不在本模块**：统一实现 `RedisJwtRevocationService` 位于 `chaos-security-redis`，由 `ChaosSecurityRedisAutoConfiguration` 装配（架构测试规则 4 禁止 `chaos-redis` 包含安全概念） |

## 依赖方式

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-redis-starter</artifactId>
</dependency>
```

## 配置

连接使用 Redisson Spring Boot Starter 标准配置（`spring.data.redis.*` 或 `spring.redis.redisson.*`）。

```yaml
chaos:
  redis:
    # 幂等、锁、限流、缓存 key、布隆过滤器、延迟队列的统一前缀，默认空（兼容旧 key）
    key-prefix: ${spring.application.name}
    # 默认 true：开启缓存 key 与两级缓存的多租户作用域隔离（自动注入 t:<tenantId> 段）
    tenant-isolation-enabled: true
    # 跨租户全局共享的公共缓存命名空间白名单（不区分租户，如公共字典、行政区划）
    global-cache-names:
      - public-dicts
    # 可选：启用 Caffeine（L1）+ Redis（L2）两级缓存（默认 false，开启后自动启用 Spring @EnableCaching）
    two-level-cache:
      enabled: true
      l1-max-size: 10000
      l1-ttl: 5m
      l2-ttl: 30m
      l2-ttl-jitter-factor: 0.1     # ±10% 随机过期抖动防缓存雪崩（取值 0.0 ~ 0.5）
      cache-null-values: true
      null-value-ttl: 30s           # 空值占位符独立短 TTL，避免长 l2-ttl 导致新写入数据长时间不可见
      single-flight: true
      broadcast-invalidation: true
      invalidation-topic: "chaos:cache:invalidation"
```

- 多个服务共用同一个 Redis 时**强烈建议**配置前缀，否则同名 key 会互相冲突（例如 A 服务消费过的消息会让 B 服务跳过）。
- 修改前缀相当于切换到新 key：滚动发布期间新旧实例的锁不互斥，延迟队列和布隆过滤器的存量数据不会迁移，请在发布窗口内评估。
- JWT 黑名单需要在授权服务和资源服务之间共享，**不受前缀影响**，固定为 `chaos:security:jwt:blacklist:`。

## 组件行为

### RedissonDistributedLock

- `leaseTime` 为 `null`/0/负数时启用 Redisson watchdog 自动续期；显式租约时 watchdog 关闭。
- 释放时如果锁已因租约到期被释放，输出 WARN 而不是静默返回；`execute` 在业务结束时发现锁已过期会输出 ERROR，提醒临界区可能失去互斥。
- `waitTime` 为 `null` 表示不等待；重复 `unlock` 安全。

```java
// 执行时间不可预估：不传租约，启用 watchdog
distributedLock.execute("order:submit:" + orderId, Duration.ofSeconds(1), null, () -> submit(orderId));
```

### RedissonIdempotentRepository

- `acquire(key, ttl)` 使用 `SET NX PX` 原子写入唯一 `ownerToken`；TTL 必须为正。
- `release(key, ownerToken)` 使用 Lua 脚本按 `ownerToken` **比较后原子删除**：当 HTTP 请求或 MQ 消费失败释放占位时，绝不会误删其他并发或重试请求已重新获取的新占位（同时保留兼容旧调用的 `saveIfAbsent` / `remove`）。

### TwoLevelCache 与事务缓存一致性（`TransactionalCacheSynchronizer`）

开启 `chaos.redis.two-level-cache.enabled=true` 后（详见 [缓存 key 与两级缓存](../capabilities/cache-key.md)）：

- **多租户自动隔离**：默认按当前 `TenantContext` / `RequestContext` 租户隔离 L1 与 L2 缓存空间（列入 `global-cache-names` 的公共缓存除外），跨租户绝不串读；
- **事务同步（`TransactionalCacheSynchronizer`）**：在活跃的 Spring 数据库事务内执行 `@CacheEvict` / `evict` / `put` 时，L2 更新与跨实例 Redis Pub/Sub 失效广播会延迟至事务 `afterCommit` 执行；若事务回滚则自动清理本地脏缓存，防止出现“事务回滚但缓存已写入脏数据”或“广播过早触发导致并发读回填旧值”。

### RedissonRateLimiter

一个 Lua 脚本内完成滑动窗口计数：

1. 用 Redis 服务端 `TIME` 计算当前窗口，避免各实例时钟偏差；
2. 按上一窗口剩余比例加权估算：`previous * (1 - elapsed) + current`，消除固定窗口边界 2 倍流量；
3. 未超限才 `INCR` 并设置过期时间，判断与自增原子执行。

key 形如 `{prefix}chaos:rate-limit:{业务key}:{窗口序号}`，业务 key 包在 hash tag 中，Redis Cluster 下窗口 key 位于同一 slot。

### BloomFilterTemplate

必须先 `create(name, expectedInsertions, falseProbability)`。未初始化时 `add` 抛出明确的 `IllegalStateException`，`mightContain` 返回 `false`。

### DelayQueueTemplate

基于 Redis 有序集合 + Lua 脚本实现，不再依赖 Redisson `RDelayedQueue` 的客户端转移任务：到期判断使用 Redis 服务端 `TIME`，
任何实例（包括从未调用 `offer` 的纯消费实例）都能直接取到到期元素。每个队列使用同一 hash tag 下的一组 key（死信另有 `:dead`、`:dead-payloads`、`:dead-reasons`）：
`{prefix}chaos:delay:{队列名}:due` / `:processing` / `:payloads` / `:attempts`，Redis Cluster 下脚本可原子执行。

| API | 语义 |
|-----|------|
| `offer(queue, value, delay)` | 投递；同一个值重复投递是多条独立消息 |
| `take(queue)` | 兼容旧 API：阻塞取出即删除（至多一次），处理中崩溃会丢失该元素 |
| `take(queue, visibilityTimeout)` / `poll(queue, visibilityTimeout)` | 至少一次：取出的 `DelayedMessage` 进入处理中，`visibilityTimeout` 内未确认则由任意实例重新投递，`deliveryCount` 递增 |
| `ack(message)` | 确认并删除；返回 `false` 表示消息已超时被重投（或已确认），本次确认无效 |
| `retry(message, delay)` | 放回队列，`delay` 后重新投递 |

```java
DelayedMessage<OrderTimeout> message = delayQueue.take("order-timeout", Duration.ofMinutes(1));
try {
    handle(message.value());          // 需要幂等：可能重复投递
    delayQueue.ack(message);
} catch (RuntimeException ex) {
    delayQueue.retry(message, Duration.ofSeconds(30));
}
```

无法解码的消息（例如类被改名）不再无限重投或丢失，而是移入死信（4.4.0+），并记录 ERROR 日志；业务也可以主动放弃一条消息：

| API | 语义 |
|-----|------|
| `deadLetter(message, reason)` | 把处理中的消息移入死信 |
| `deadLetters(queue, offset, limit)` | 按进入时间查询死信的原因与投递次数，不含消息内容 |
| `replayDeadLetter(queue, id, delay)` | 延迟 `delay` 后重新投递 |
| `deleteDeadLetter(queue, id)` | 删除 |

死信不会自动过期，需要监控并处理。阻塞 `take` 通过轮询实现：队列为空时每 200ms（构造参数 `pollInterval`）检查一次，下一个元素未到期时休眠到到期时间（不超过轮询间隔）。
可见性超时应大于单条消息的最长处理时间，否则消息会在处理过程中被重投。

升级兼容：旧版本数据位于 `{prefix}{队列名}` 列表与 Redisson `redisson_delay_queue_timeout:{...}` 等内部 key。新版本读取队列时如发现旧数据，
会临时启用 `RDelayedQueue` 转移旧的未到期元素并优先消费旧就绪列表（取出即删除，`DelayedMessage.legacy()` 为 `true`），
旧数据清空后停止；没有旧数据时每 60 秒复查一次，覆盖滚动升级期间旧实例继续投递的情况。滚动升级期间旧实例无法消费新格式的消息。

### RedisJsonOperations（4.3.0+）

把"对象转 JSON 存 Redis、读出来再反序列化"这段重复代码收拢到一处，使用应用容器中的 `JsonMapper`（与 Web 层同一套 Jackson 配置，
但按原值写入：不做 `@Sensitive` 脱敏、不把大 `Long` 转成字符串、不输出 `@Dict` Label）。
容器中有 `StringRedisTemplate` 或 `RedisConnectionFactory` 时自动注册（测试排除了 Redis 自动装配时请用 `@MockitoBean RedisJsonOperations`）；它不是 `StringRedisTemplate` 的全量封装，Hash、List、计数等请直接用 `StringRedisTemplate`，
缓存回源、锁、限流、批量读写用上面对应的组件。

| API | 语义 |
| --- | --- |
| `set(key, value)` / `set(key, value, ttl)` | 序列化为 JSON 写入，覆盖已有值；`value` 不能为 `null`，`ttl` 必须为正 |
| `setIfAbsent(key, value, ttl)` | `SET NX PX`，写入成功返回 `true` |
| `get(key, Class)` / `get(key, TypeReference)` | 返回 `Optional`；key 不存在**或值无法反序列化**时为空 |
| `multiGet(keys, Class)` | 一次 `MGET`，按传入顺序返回存在且可读的 key → 值 |
| `delete(key)` | 删除，key 存在时返回 `true` |
| `withKeyPrefix(prefix)` | 返回给每个 key 加前缀的视图 |

**key 前缀需要显式选择**：默认 Bean 不加 `chaos.redis.key-prefix`。给其他服务读的约定 key（例如网关读取的租户状态、访问策略）必须原样写入；
只在本服务内部使用的 key 用 `withKeyPrefix(redisKeyPrefix)`，避免多个服务共用一个 Redis 时冲突。

```java
@Component
public class RedisTenantDescriptorAdapter implements TenantStatusPublisher {

    private final RedisJsonOperations redisJson;

    public RedisTenantDescriptorAdapter(RedisJsonOperations redisJson) {
        this.redisJson = redisJson;                                    // 网关读取的约定 key，不加前缀
    }

    @Override
    public void publish(TenantDescriptorDTO descriptor) {
        redisJson.set("iam:tenant:descriptor:" + descriptor.tenantId(), descriptor);
    }
}

// 服务内部 key：加 chaos.redis.key-prefix
RedisJsonOperations drafts = redisJson.withKeyPrefix(redisKeyPrefix);
drafts.set("checkout:draft:" + userId, draft, Duration.ofMinutes(30));
Optional<CheckoutDraft> draft = drafts.get("checkout:draft:" + userId, CheckoutDraft.class);
```

默认 Bean 不加前缀也不带租户段，是为了不让已有 key 失效。新服务（或可以接受旧 key 失效的服务）可以让默认 Bean 直接带上两者：

```yaml
chaos:
  redis:
    json:
      key-prefix-enabled: true   # 默认 false；给默认 Bean 的 key 加 chaos.redis.key-prefix
      tenant-scoped: true        # 默认 false；key 带租户段 t:<租户 ID>:，没有租户上下文时为 global:
```

开启后旧 key 不再被读到，需要先迁移或等它们过期；跨服务约定的 key 仍应使用不带前缀的实例（自行 `new RedisJsonOperations(...)`）。代码里也可以用 `redisJson.withTenantScope()` 只对个别用途加租户段。

读到的值不是合法 JSON 或与目标类型不匹配时（例如类结构变化后读到旧数据），记录 WARN 日志（只含 key 与目标类型，不含值）并按不存在处理，
调用方可以回源重建；写入时序列化失败属于编程错误，直接抛出。

## 序列化

`StringRedisTemplate` 保持 UTF-8 字符串序列化。其余 `RedisTemplate` 的值序列化器在装配时被统一替换（`RedisSerializationSupport`）：

- 存在 Jackson 时为 `SafeJacksonRedisSerializer`：支持 `record` 与 `java.time` 类型，带反序列化黑名单；两级缓存的 L2 同样使用它；
- 不存在 Jackson 时回退为带 `ObjectInputFilter` 白名单的 JDK 序列化器；
- 不再使用无过滤的 `JdkSerializationRedisSerializer`。从旧序列化方式切换时，Redis 中已有的二进制缓存无法读取，
  可修改 `chaos.redis.key-prefix` 让新旧实例使用不同的 key 空间。

授权服务器的会话存储使用独立的 `RedisTemplate`，见 [chaos-security-redis](chaos-security-redis.md)。

## 自动装配顺序

`ChaosRedisAutoConfiguration` 在 `RedissonAutoConfigurationV4` 之后、`ChaosWebAutoConfiguration`、`ChaosJobAutoConfiguration`、`ChaosNumberAutoConfiguration` 之前执行，保证 Redis 版锁、幂等、限流、单号与推送转发先于 Noop/InMemory 兜底实现注册；安全领域的 Redis JWT 黑名单与动态授权策略则由独立的 `ChaosSecurityRedisAutoConfiguration` 先于 `ChaosSecurityAutoConfiguration` / `ChaosAuthorizationAutoConfiguration` 装配。

## 测试

```bash
# 单元测试（Mockito）
./mvnw -pl chaos-data/chaos-redis -am test
# 真实 Redis 集成测试（Testcontainers，需要 Docker）
./mvnw -pl chaos-data/chaos-redis,chaos-security/chaos-security-redis -am -Pchaos-integration-test verify
```

JWT 黑名单集成测试位于 `chaos-security/chaos-security-redis/src/integration-test`（实现类所在模块）。

## 注意事项

- 禁止新增 `RedisUtil` 大杂烩；按锁、布隆过滤器、延迟队列、Lua、幂等分别建模。
- `RedissonIdempotentRecordStore` 的快照 key 在幂等 key 后追加 `:response`，与占位 key 分离；
  固定使用 `StringCodec`，业务替换 Redisson 全局编解码器不会导致滚动发布期间读写格式不一致。
- `LuaScriptExecutor` 使用 Redisson 默认 codec 编码参数；传字符串参数时建议自行使用 `StringCodec` 的 `RScript`。
