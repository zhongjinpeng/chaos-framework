# 服务端推送（SSE：一次性票据、`Last-Event-ID` 断线重放与优雅停机）

订单状态变化、异步导入导出完成、站内实时通知等服务端主动下行场景使用 Server-Sent Events（SSE）：浏览器原生 `EventSource` 自动重连，走标准 HTTP 长连接，经 `chaos-gateway`（自动豁免并发信号量舱壁）与 Nginx 转发开箱即用。

## 组成

| 类型 | 模块 | 说明 |
| --- | --- | --- |
| `PushService` | `chaos-web` | 业务发送入口：`pushToUser(userId, event, payload)`、`pushToTenant(event, payload)` 及支持显式指定 `tenantId` / `eventId` 的后台重载 |
| `PushController` & `PushTicketAuthenticationFilter` | `chaos-web` | `POST /api/push/tickets`（需 Bearer 认证，签发短期一次性 `ticket`）与 `GET /api/push/connect?ticket=...`（核销票据建立 SSE 流） |
| `PushReplayHandler` | `chaos-web` | **断线重连消息补发 SPI**：客户端重连携带 `Last-Event-ID` 请求头时按 `(tenantId, userId, lastEventId)` 顺序补发遗漏事件 |
| `SseConnectionRegistry` | `chaos-web` | 本实例连接池、每连接有界队列（256 条）+ 单写者串行投递（同一连接严格按发布顺序写出，投递使用虚拟线程；单次写出超过 `max(30s, 3×心跳间隔)` 的连接被摘除并计入 `chaos.push.dropped{reason="stalled"}`，慢客户端不会拖住其他用户）、按连接合并的心跳、单用户/单实例全局连接数上限保护、指标 `chaos.push.connections` 与丢弃计数 `chaos.push.dropped`，以及**容器优雅停机主动排空关闭** |
| `ReactiveSseConnectionRegistry` | `chaos-web-reactive` | WebFlux 版本，语义与 Servlet 一致：每连接有界单播缓冲（256 条，按发布顺序写出，补发先于实时消息）、写满丢弃并计入 `chaos.push.dropped{reason="queue-full"}`、按连接合并的心跳、完成/出错/超时/取消时释放连接槽位 |
| `PushTicketStore` | `chaos-core` / `chaos-redis` | 一次性短期连接票据存储：`InMemoryPushTicketStore`（仅开发，生产阻断）与 `RedisPushTicketStore`（Lua `GETDEL` 跨实例原子单次核销） |
| `PushRelay` | `chaos-core` / `chaos-redis` | 多实例广播转发：`LocalPushRelay`（仅单机，生产阻断）与 `RedisPushRelay`（Redis Pub/Sub 跨节点投递） |

## 配置

```yaml
chaos:
  web:
    push:
      enabled: true
      connection-timeout: 30m       # 单次连接最长保持时长，到期后 EventSource 自动重连
      heartbeat-interval: 25s       # 心跳注释帧间隔，应小于网关、Nginx、SLB 的空闲读超时
      max-connections-per-user: 5   # 同一用户在本实例的最大并存标签页连接数，超出时主动关闭最早连接
      max-total-connections: 10000  # 本实例全局最大 SSE 连接数，超出时返回 429 防句柄耗尽
      ticket-ttl: 30s               # POST /api/push/tickets 签发的一次性短期票据有效期
```

多实例生产环境必须引入 `chaos-redis-starter`：一次性票据通过 `RedisPushTicketStore` 跨实例原子核销，推送事件通过 Redis Pub/Sub 频道 `<key-prefix>chaos:push` 分发到持有目标用户连接的所有节点；生产模式下若仍使用 `LocalPushRelay` 或 `InMemoryPushTicketStore` 会被启动安全检查直接阻断。

## 使用

### 1. 服务端推送（或作为 `NotificationService` 的 `push` 渠道自动接入）

```java
// 直接推送业务事件（带唯一事件 ID 以便断线重连按 Last-Event-ID 补发）
pushService.pushToUser(order.buyerId(), "order-paid", new OrderPaidPush(order.orderNo(), order.paidAt()));
```

> 需要断线补发的消息，应先保存再推送，并把保存的 ID 作为 `eventId`。`push` 渠道在没有传入时会自动生成 ID，但业务侧查不到它。

> 当容器同时启用 `NotificationService` 与 `PushRelay` 时（`chaos.service.notify.push-enabled=true` 默认开启），还会自动注册名为 `push` 的站内通知渠道，详见 [消息通知](notification.md)。

### 2. 前端一次性票据建连（避免把长期 Bearer Token 暴露在 URL 查询串与访问日志中）

浏览器原生 `EventSource` API 不支持设置 `Authorization` 请求头。若直接将长期 JWT 拼在 URL 参数中，令牌会残留在网关、Nginx 访问日志与浏览器历史中。Chaos 采用**两步短期一次性票据兑换**：

```javascript
async function connectSse() {
  // 第一步：携带 Bearer Token 换取 30 秒有效、仅可使用一次的随机 ticket
  const res = await fetch('/api/push/tickets', {
    method: 'POST',
    headers: { Authorization: `Bearer ${accessToken}` }
  });
  const { data } = await res.json();

  // 第二步：用一次性 ticket 建立 SSE 连接（核销即焚，重放无效）
  const source = new EventSource(`/api/push/connect?ticket=${encodeURIComponent(data.ticket)}`);
  source.addEventListener('order-paid', event => {
    const payload = JSON.parse(event.data);
    // 刷新订单状态；event.lastEventId 为服务端分配的事件 ID
  });
  return source;
}
```

> 注意：`EventSource` 因超时或滚动发布断开后再次重连时，原一次性 `ticket` 已被消费，前端在 `onerror` 中重新调一次 `POST /api/push/tickets` 获取新票据建连（若使用 `@microsoft/fetch-event-source` 则可携带新 `ticket` 与上次收到的 `Last-Event-ID` 头）。

### 3. `Last-Event-ID` 断线重连补发（`PushReplayHandler`）

对可靠性要求较高的站内信或进度流，业务可注册 `PushReplayHandler` Bean：客户端建连请求携带 `Last-Event-ID` 请求头时，`PushController` 会在注册完新连接后立即调用该接口按序补发断线窗口内遗漏的事件：

```java
@Bean
PushReplayHandler pushReplayHandler(RecentPushEventStore recentStore) {
    return (tenantId, userId, lastEventId) ->
            recentStore.findAfter(tenantId, userId, lastEventId, 50);
}
```

## 优雅停机与网关协同

- **容器优雅停机排空**：`SseConnectionRegistry` 接入 Spring 容器生命周期（`SmartLifecycle` / `@PreDestroy`），滚动发布收到 `SIGTERM` 时立即停止心跳任务并主动完成（`complete()`）全部在途 `SseEmitter`，不会让长连接拖满 `spring.lifecycle.timeout-per-shutdown-phase`（30s）导致容器被 `SIGKILL` 强杀。
- **网关长连接舱壁豁免**：`chaos-gateway` 的 `GatewayResilienceFilter` 自动识别 `Accept: text/event-stream` 请求并豁免路由并发信号量舱壁与短超时预算，防止 SSE 长连接占满普通 REST 接口的并发配额。
- **租户强隔离**：`PushService` 与 `PushTicket` 均绑定认证态 `tenantId`，绝不跨租户串推；实时活跃连接数暴露为 `chaos.push.connections` Gauge 指标。
