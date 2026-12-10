# 幂等与响应回放（chaos-core + chaos-web + chaos-web-reactive + chaos-mq + chaos-redis）

> 仓库中不存在独立的 `chaos-idempotent` 模块。幂等契约位于 `chaos-core`（包 `com.chaos.core.idempotent`），HTTP（Servlet / WebFlux）、MQ 与 Redis 适配分布在各自模块。

## 组成

| 能力 | 位置 |
| --- | --- |
| `IdempotentRepository`（`acquire` / `release(key, ownerToken)`、带载荷指纹的原子占位 `acquire(key, ttl, fingerprint)` → `IdempotentAcquisition`，及兼容 `saveIfAbsent` / `remove`） | `chaos-core` |
| `IdempotentRecordStore`、`IdempotentRecord`、`IdempotentRecordCodec`（首次响应快照，支持多值响应头） | `chaos-core` |
| `@Idempotent` 注解、`IdempotentKeyGenerator`（按租户/用户/方法/路径隔离，可选包含查询串与请求体摘要） | `chaos-web`（`com.chaos.web.idempotent`） |
| HTTP 幂等拦截器 `IdempotentInterceptor` 与有界流式采集回放过滤器 `IdempotentResponseReplayFilter`（`BoundedBodyCaptureResponseWrapper`） | `chaos-web` |
| WebFlux 响应式非阻塞幂等过滤器 `ReactiveIdempotentWebFilter`（支持 ReactiveRedis 与 Redisson 桥接，可选载荷指纹） | `chaos-web-reactive` |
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
      # 可选：校验查询参数与请求体的 SHA-256 指纹，同一 Idempotency-Key 换了请求内容返回 422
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
- **可选请求体指纹（`include-payload-digest`）**：默认 `false` 仅按方法、路径、租户、用户与 `Idempotency-Key` 隔离；设为 `true` 时框架在可读请求体包装层计算查询串与请求体的 SHA-256 指纹，与占位一起保存在 `IdempotentRepository`（`<幂等键>:fp=<sha256>`）。按 IETF Idempotency-Key 草案语义，同一个 key 携带不同载荷再次提交返回 `422`（`COMMON_IDEMPOTENT_PAYLOAD_MISMATCH`），既不执行业务也不回放另一份载荷的响应；载荷相同时仍按既有规则返回 409 或回放。指纹不再拼入幂等键本身（此前不同载荷会被当作新请求再执行一次）。指纹覆盖完整请求体，请求体上限为 `chaos.web.idempotent.max-payload-digest-size`（默认 `1MB`，Servlet 与 WebFlux 共用），超过上限的幂等请求返回 `413`（`COMMON_PAYLOAD_TOO_LARGE`），不执行业务。
- **占位与指纹原子写入**：占位时调用 `IdempotentRepository#acquire(key, ttl, fingerprint)`，指纹随占位值一起原子写入（Redis 实现的占位值为 `<ownerToken>|fp=<sha256>`，单 key Lua 脚本完成"不存在则占位，否则比较指纹"，兼容 Redis Cluster），并发到达的同载荷重复请求不会落在"已占位、指纹尚未写入"的窗口里被误判为 422。独立的 `<幂等键>:fp=<sha256>` 标记仍会写入，只用于占位过期后、响应快照仍在时的回放校验。自定义仓储未覆盖该方法时退化为先占位后写标记的旧行为（存在上述窗口），集中式实现应覆盖它。
- **WebFlux 同样支持**：`chaos.web.idempotent.include-payload-digest=true` 语义与 Servlet 相同：JSON / XML / `text/*` 请求体整体参与摘要，上限同为 `max-payload-digest-size`（`Content-Length` 超限时直接返回 413），`application/x-www-form-urlencoded` 按表单参数摘要，`multipart/` 只摘要查询串；`ReactiveIdempotentRepository` 同步新增 `acquire(key, ttl, fingerprint)`、`exists`、`save`（内存、ReactiveRedis 与 Redisson 桥接实现均为原子实现）。
- **集群必须使用 Redis**：内存快照仅存于单机，生产模式下 `InMemoryIdempotentRecordStore` 会被 `ProductionSafetyEnforcer` 拦截阻断启动。
- **独立快照键与版本化线格式**：响应快照使用 `<idempotentKey>:response` 独立键存储，编码由无序列化框架依赖的 `IdempotentRecordCodec` 统一管理，滚动升级安全。
