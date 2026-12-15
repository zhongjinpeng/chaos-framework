# <服务名> 服务设计

| 项 | 内容 |
| --- | --- |
| 服务 | `<spring.application.name>` |
| 状态 | 草稿 |
| 负责人 | <姓名> |
| 评审人 | <姓名> |
| 最后更新 | <YYYY-MM-DD> |
| 关联 | <需求单号>、<ADR 编号> |

## 1. 背景与目标

<为什么需要这个服务或这次变更；要解决的问题用可验证的结果描述，例如“下单接口 P99 小于 200ms”。>

## 2. 范围

| 范围内 | 范围外（非目标） |
| --- | --- |
| <本服务负责的能力> | <明确不做的事情及由谁负责> |

## 3. 架构风格

- 风格：DDD / 传统分层 / 模块化单体
- 理由：<业务复杂度、不变量数量、是否需要跨服务事件协同>
- 是否启用 CQRS：否 / 是（理由）

## 4. 模块划分

| 业务包 | 职责 | 对外公开（门面 / service 接口、事件） |
| --- | --- | --- |
| `<com.acme.order.order>` | <示例：订单创建、支付、取消> | <`OrderFacade`、`OrderCreatedEvent`> |

## 5. 依赖关系

```mermaid
flowchart LR
    Gateway["example-gateway"] --> Self["<本服务>"]
    Self -->|"order-api（同步）"| Order["example-order-service"]
    Self -->|"example.order.created（异步）"| MQ[("Kafka")]
```

| 依赖 | 方式 | 用途 | 超时 | 失败处理 |
| --- | --- | --- | --- | --- |
| <`example-order-service`> | <`order-api` OpenFeign> | <核验订单> | <2s> | <返回 `ORDER_UNAVAILABLE`，不重试> |
| <MySQL> | <JDBC> | <业务数据> | <连接池 3s> | <事务回滚> |

## 6. 核心流程

```mermaid
sequenceDiagram
    participant C as 调用方
    participant S as <本服务>
    participant O as <下游服务>
    C->>S: <POST /api/orders/create>
    S->>O: <远程核验（本地事务外）>
    S->>S: <本地事务：写业务表 + outbox>
    S-->>C: <Result>
```

<逐步说明关键判断与异常分支。>

## 7. 数据一致性

| 场景 | 方案 | 失败与补偿 |
| --- | --- | --- |
| <创建订单并通知库存> | <本地事务 + Outbox（`OutboxIntegrationEventRelay`）> | <投递失败按退避重试，超过次数进入死信并告警> |

## 8. 安全

| 项 | 设计 |
| --- | --- |
| 鉴权动作 | <`order:create`、`order:read`> |
| 租户隔离 | <共享库行级隔离，租户来自登录用户> |
| 数据权限 | <`@DataScope("order")`：普通用户只看自己的订单> |
| 敏感字段 | <`buyerMobile` 出参 `@Sensitive(MOBILE)`> |

## 9. 可靠性

| 项 | 设计 |
| --- | --- |
| 幂等 | <写接口 `@Idempotent` + `Idempotency-Key`；消费端按消息 ID> |
| 限流 | <`@RateLimit(permitsPerSecond = 50)`，生产使用 Redis 集群限流> |
| 超时与重试 | <远程调用 2s，不自动重试写操作> |
| 降级 | <下游不可用时返回 503 类错误码，不返回伪造数据> |

## 10. 可观测性

| 指标 / 日志 | 告警条件 |
| --- | --- |
| <Outbox 积压条数> | <超过 1000 持续 5 分钟> |
| <5xx 比例> | <超过 1% 持续 5 分钟> |

## 11. 配置项

| 配置项 | 类型 | 默认值 | 单位 | 说明 |
| --- | --- | --- | --- | --- |
| `<order.payment-timeout>` | `Duration` | `<15m>` | — | <未支付订单自动取消时间> |

## 12. 部署

<实例数、资源规格、依赖中间件、对应的 `application-prod.yml` 关键项；生产前逐项核对框架文档 `checklists/web-service.md`（生产检查清单）。>

## 13. 风险与待定问题

| 问题 | 影响 | 负责人 | 结论期限 |
| --- | --- | --- | --- |
| <> | <> | <> | <> |

## 变更记录

| 日期 | 内容 | 变更人 |
| --- | --- | --- |
| <YYYY-MM-DD> | 初稿 | <姓名> |
