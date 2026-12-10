# <限界上下文> 领域模型设计

| 项 | 内容 |
| --- | --- |
| 服务 | `<spring.application.name>` |
| 状态 | 草稿 |
| 负责人 | <姓名> |
| 评审人 | <姓名> |
| 最后更新 | <YYYY-MM-DD> |
| 关联 | <服务设计、ADR 编号> |

## 1. 通用语言

| 术语 | 含义 | 代码中的名称 |
| --- | --- | --- |
| <订单> | <买家一次购买的交易记录> | `Order` |

## 2. 聚合

### 2.1 `<Order>`（聚合根）

| 项 | 内容 |
| --- | --- |
| 标识 | `<Long id>`，业务唯一键 `<orderNo>` |
| 包含 | <实体、值对象> |
| 不变量 | <金额必须大于 0；只有 CREATED 可支付；已支付不可取消> |
| 并发控制 | <乐观锁 `version`，冲突返回 `ORDER_CONCURRENT_MODIFICATION`> |
| 写仓储 | `<OrderRepository>`（`domain/repository`）：`save`、`findById`、`remove`，不含分页和读视图 |
| 读侧查询 | `<OrderQueryRepository>`（`application/port`）：`page`、`findResultById`，返回 `<OrderResult>` |

不变量全部在聚合根方法内校验，违反时抛 `DomainException`，由应用层转换为错误码。

## 3. 状态流转

```mermaid
stateDiagram-v2
    [*] --> CREATED: create
    CREATED --> PAID: pay
    CREATED --> CANCELED: cancel
    PAID --> [*]
    CANCELED --> [*]
```

| 当前状态 | 操作 | 目标状态 | 前置条件 | 产生事件 |
| --- | --- | --- | --- | --- |
| <CREATED> | <pay> | <PAID> | <未超过支付时限> | <`OrderPaidEvent`> |

## 4. 领域事件

| 事件 | 触发时机 | 进程内订阅方 | 是否转换为集成事件 |
| --- | --- | --- | --- |
| `<OrderCreatedEvent>` | <订单创建成功> | <无> | <是：`OrderCreatedIntegrationEvent`，见事件设计> |

## 5. 领域服务与规约

| 名称 | 职责 | 为何不放在聚合内 |
| --- | --- | --- |
| <> | <> | <跨多个聚合的规则> |

## 6. 应用层用例

| 用例 | 应用服务方法 | 事务 | 涉及聚合 |
| --- | --- | --- | --- |
| <创建订单> | `<OrderApplicationService#createOrder>` | <`TransactionExecutor`> | <Order> |

## 变更记录

| 日期 | 内容 | 变更人 |
| --- | --- | --- |
| <YYYY-MM-DD> | 初稿 | <姓名> |
