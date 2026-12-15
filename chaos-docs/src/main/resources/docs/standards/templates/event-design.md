# <服务名> 事件设计

| 项 | 内容 |
| --- | --- |
| 服务 | `<spring.application.name>` |
| 状态 | 草稿 |
| 负责人 | <姓名> |
| 评审人 | <姓名> |
| 最后更新 | <YYYY-MM-DD> |
| 关联 | <服务设计、领域模型设计> |

## 1. 事件清单

| 事件 | 主题（Topic） | 事件类型 | 版本 | 生产方 | 已知消费方 |
| --- | --- | --- | --- | --- | --- |
| `OrderCreatedIntegrationEvent` | `example.order.created` | `order.created` | 1 | `example-order-service` | <> |

集成事件定义在 `<order-api>` 的 `<api/event>` 包，通过 `IntegrationEventConverter` + `OutboxIntegrationEventRelay`
在业务事务内写入 Outbox，再异步投递。

## 2. 事件详情

### 2.1 `OrderCreatedIntegrationEvent`

| 项 | 内容 |
| --- | --- |
| 触发时机 | <订单创建事务提交> |
| 来源领域事件 | `<OrderCreatedEvent>` |
| 幂等键 | `eventId`（消费方按此去重） |
| 分区 / 顺序 | <按 `aggregateId` 分区，同一订单有序> |

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `eventId` | `String` | 事件唯一 ID |
| `aggregateId` | `String` | 订单编号 |
| `tenantId` | `String` | 租户 ID |
| `amount` | `BigDecimal` | 订单金额，单位：元 |
| `occurredAt` | `Instant` | 发生时间 |

消息头：`X-Event-Type`、`X-Event-Schema-Version`、`X-Aggregate-Id`、`X-Tenant-Id` 与 trace 头由框架写入。

## 3. 投递与消费保证

| 项 | 设计 |
| --- | --- |
| 投递语义 | 至少一次（Outbox 重试） |
| 重试与死信 | <指数退避，超过 N 次进入死信并告警> |
| 消费幂等 | `IdempotentMessageConsumer`，按 `eventId` |
| 上下文恢复 | `ContextRestoringMessageConsumer`，恢复 trace 与租户 |
| 消费失败 | <业务可重试时抛 `MessageRetryLaterException`；不可重试时记录并告警> |

## 4. 兼容性

- 只新增可选字段视为兼容，`schemaVersion` 不变。
- 删除、改名字段或改变含义时提升 `schemaVersion`，新旧版本并行投递至所有消费方完成迁移。

## 变更记录

| 日期 | 内容 | 变更人 |
| --- | --- | --- |
| <YYYY-MM-DD> | 初稿 | <姓名> |
