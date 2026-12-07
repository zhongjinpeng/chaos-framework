# 服务端推送（SSE）

订单状态变化、导出任务完成、系统通知等需要服务端主动告诉浏览器的场景，用 Server-Sent Events：浏览器原生 `EventSource`
自动重连，走普通 HTTP，经过网关、Nginx 无需额外配置。

## 组成

| 类型 | 模块 | 说明 |
| --- | --- | --- |
| `PushService` | chaos-web | 业务入口：`pushToUser(userId, event, payload)`、`pushToTenant(event, payload)` 及后台显式 `tenantId` 重载 |
| `PushController` | chaos-web | `POST /api/push/tickets`（Bearer 鉴权签发一次性短期票据）与 `GET /api/push/connect?ticket=...` |
| `SseConnectionRegistry` | chaos-web | 本实例连接登记、有界异步心跳与发送、单用户及全局最大连接数上限保护 |
| `PushTicketStore` | chaos-core / chaos-redis | 一次性连接票据存储：`InMemoryPushTicketStore`（仅开发）与 `RedisPushTicketStore`（Lua 原子单次消费） |
| `PushRelay` | chaos-core / chaos-redis | 把消息转发到所有实例：`LocalPushRelay`（仅单实例）、`RedisPushRelay`（Redis Pub/Sub） |

## 配置

```yaml
chaos:
  web:
    push:
      enabled: true
      connection-timeout: 30m       # 到期后 EventSource 自动重连
      heartbeat-interval: 25s       # 小于网关、Nginx、负载均衡的空闲超时
      max-connections-per-user: 5   # 同一用户的标签页数，超过关闭最早的连接
      max-total-connections: 10000  # 单实例总连接上限，超出返回 429
      ticket-ttl: 30s               # 一次性建连票据有效期
```

多实例部署必须引入 `chaos-redis-starter`：用户的连接可能在任意实例上，消息通过 Redis 频道 `<key-prefix>chaos:push`
转发到所有实例，且连接票据由 `RedisPushTicketStore` 跨节点原子核销。生产模式下开启推送而只有 `LocalPushRelay` 或 `InMemoryPushTicketStore` 时启动失败。

## 使用

```java
pushService.pushToUser(order.buyerId(), "order-paid", new OrderPaidPush(order.orderNo(), order.paidAt()));
```

前端（原生 `EventSource` 不支持自定义 `Authorization` 请求头，先通过普通已鉴权请求换取短期一次性 `ticket` 再建连）：

```javascript
const res = await fetch('/api/push/tickets', {
  method: 'POST',
  headers: { Authorization: `Bearer ${accessToken}` }
});
const { data } = await res.json();
const source = new EventSource(`/api/push/connect?ticket=${encodeURIComponent(data.ticket)}`);
source.addEventListener('order-paid', event => {
  const payload = JSON.parse(event.data);
  // 刷新订单状态
});
```

## 边界

- 只能推送给当前租户（租户取自请求上下文；MQ 消费、定时任务中由上下文还原），不能跨租户推送。
- 投递是“尽力而为”：用户不在线、连接正在重连、实例重启期间的消息会丢失。推送只用于提醒“有变化”，
  前端收到后（以及每次重连后）应调用查询接口获取最新状态，不要把推送内容当作唯一数据来源。
- 每个连接占用一个异步请求（不占用请求线程），连接数受容器配置与内存约束；单实例连接数在 `SseConnectionRegistry#connectionCount` 中可查。
- 只支持服务端到浏览器的单向推送；需要浏览器频繁上行消息（协同编辑、聊天输入）时使用 WebSocket，框架暂未提供。
