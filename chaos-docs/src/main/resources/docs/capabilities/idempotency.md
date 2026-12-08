# 幂等与响应回放（chaos-core + chaos-web + chaos-web-reactive + chaos-mq + chaos-redis）

> 仓库中不存在独立的 `chaos-idempotent` 模块。幂等契约位于 `chaos-core`（包 `com.chaos.core.idempotent`），HTTP（Servlet / WebFlux）、MQ 与 Redis 适配分布在各自模块。

## 组成

| 能力 | 位置 |
| --- | --- |
| `IdempotentRepository`（`acquire` / `release(key, ownerToken)` 及兼容 `saveIfAbsent` / `remove`） | `chaos-core` |
| `IdempotentRecordStore`、`IdempotentRecord`、`IdempotentRecordCodec`（首次响应快照，支持多值响应头） | `chaos-core` |
| `@Idempotent` 注解、`IdempotentKeyGenerator`（按租户/用户/方法/路径隔离，可选包含查询串与请求体摘要） | `chaos-web`（`com.chaos.web.idempotent`） |
| HTTP 幂等拦截器 `IdempotentInterceptor` 与有界流式采集回放过滤器 `IdempotentResponseReplayFilter`（`BoundedBodyCaptureResponseWrapper`） | `chaos-web` |
| WebFlux 响应式非阻塞幂等过滤器 `ReactiveIdempotentWebFilter`（支持 ReactiveRedis 与 Redisson 桥接） | `chaos-web-reactive` |
| MQ 两段式（PROCESSING / DONE）幂等消费 `IdempotentMessageConsumer` | `chaos-mq` |
| Redis 存储 `RedissonIdempotentRepository`（Lua 比较后删除）、`RedissonIdempotentRecordStore` | `chaos-redis` |
| 内存存储 `InMemoryIdempotentRepository`、`InMemoryIdempotentRecordStore`（仅开发/测试，生产阻断） | `chaos-core` `core.idempotent.support` |

## 依赖方式

引入 `chaos-redis-starter` 后自动使用 Redisson 存储；未引入 Redis 时开发模式回退内存实现，生产模式下会被 `ProductionSafetyEnforcer` 直接阻断启动。

## 持有者令牌安全释放（`acquire` / `release`）

旧式无条件 `remove(key)` 在极端超时重发场景下存在竞态风险：请求 A 超时失败准备清理占位时，若占位恰已过期且请求 B 刚刚抢到同一个 key，无条件 `remove` 会误删请求 B 的占位。

框架通过 `IdempotentRepository#acquire(key, ttl)` 返回唯一 `ownerToken`，失败清理统一调用 `release(key, ownerToken)`（Redisson 实现使用 Lua 脚本**比较 `ownerToken` 一致后才原子删除**，内存实现按并发映射条目精确匹配移除）：

- HTTP 请求抛异常或响应状态码 `>= 400` 时安全释放本请求持有的占位，客户端可用原 `Idempotency-Key` 立即重试；
- MQ 消费失败抛异常时同样按 `ownerToken` 安全释放 `PROCESSING` 标记，等待 Broker 重投。

## 示例

Servlet 写接口（默认要求客户端携带 `Idempotency-Key` 请求头，缺失返回 400）：

```java
@PostMapping("/create")
@Idempotent
public OrderSummary createOrder(@Valid @RequestBody CreateOrderRequest request) {
    return orderApplicationService.createOrder(request);
}
```

MQ 消费（Spring Kafka 默认由 `chaos.mq.consumer.kafka-auto-wrap=true` 自动织入，手工包装可使用 `ReliableMessageConsumerFactory`）：

```java
MessageConsumer<OrderPaidEvent> consumer = reliableMessageConsumerFactory.wrap(
        envelope -> pointsService.grant(envelope.payload()));
```

## 请求体摘要与重复请求响应回放

默认重复请求返回 `409`（`COMMON_IDEMPOTENT_REJECTED`）。开启响应回放后，重复请求直接返回首次执行的状态码、响应体和 `stored-headers`（支持多值同名响应头，默认 `Location`），并附带响应头 `Idempotency-Replayed: true`：

```yaml
chaos:
  web:
    idempotent:
      ttl: 5m
      # 可选：将查询参数与请求体 SHA-256 摘要并入幂等键，防止不同请求体误复用同一 Idempotency-Key
      include-payload-digest: false
      replay:
        enabled: true          # 默认 false
        max-body-size: 64KB    # 有界流式旁路缓冲上限；超出即放弃快照，不阻碍大响应流式输出，重复请求退回 409
        stored-headers:
          - Location
```

三种状态的行为：

| 首次请求状态 | 重复请求结果 |
| --- | --- |
| 已完成且成功（`< 400`） | 回放首次响应（附带 `Idempotency-Replayed: true`） |
| 仍在执行中（含异步未完成阶段） | `409`，调用方稍后重试即可拿到回放 |
| 已失败（状态码 `>= 400` 或抛异常） | 占位已按 `ownerToken` 安全释放，重新执行业务 |

按接口关闭回放：响应体很大或包含一次性内容（验证码图片、预签名下载流）时声明 `@Idempotent(replay = false)`。

### 实现机制与边界

- **有界流式旁路缓冲（`BoundedBodyCaptureResponseWrapper`）**：替代会将完整响应体攒在内存里的 `ContentCachingResponseWrapper`。响应写出时直接透传底层 Servlet 输出流，仅在 `max-body-size`（默认 `64KB`）上限内旁路拷贝字节；一旦超出上限立即停止拷贝并计入 `chaos.idempotent.record.skipped{reason="too-large"}`，**绝不会在大文件下载或流式导出接口上引发 OOM**。
- **完整支持异步控制器响应**：返回 `CompletableFuture`、`DeferredResult` 或 `Callable` 的异步接口，过滤器会挂载 `AsyncListener` 在异步派发全部写完后准确采集最终状态码与响应体并写入 `IdempotentRecordStore`（异步超时或报错时同样安全释放占位）。
- **可选请求体指纹（`include-payload-digest`）**：默认 `false` 仅按方法、路径、租户、用户与 `Idempotency-Key` 隔离；设为 `true` 时框架在可读请求体包装层计算查询串与请求体的 SHA-256 摘要拼入幂等键。
- **集群必须使用 Redis**：内存快照仅存于单机，生产模式下 `InMemoryIdempotentRecordStore` 会被 `ProductionSafetyEnforcer` 拦截阻断启动。
- **独立快照键与版本化线格式**：响应快照使用 `<idempotentKey>:response` 独立键存储，编码由无序列化框架依赖的 `IdempotentRecordCodec` 统一管理，滚动升级安全。
