# chaos-domain

## 职责

DDD 战术构造块，只包含领域建模所需的纯抽象。源码目录为 `chaos-foundation/chaos-domain`，只依赖 `chaos-core`，
不依赖 Spring、ORM 或任何中间件。

> 只有采用 DDD 的服务才需要依赖本模块。传统分层服务与 `*-api` 契约模块如果只需要分页，依赖 `chaos-core`
> （`PageQuery` / `PageResult` 位于 `com.chaos.core.result`）；缓存 key 策略位于 `chaos-redis`（`com.chaos.redis.key`）。

| 包 | 类型 | 说明 |
| --- | --- | --- |
| `com.chaos.domain.model` | `Entity`、`ValueObject`、`Identifier`、`AggregateRoot`、`DomainEvent`、`DomainException`、`DomainFactory` | 实体按标识判等；聚合根登记领域事件并携带乐观锁版本 |
| `com.chaos.domain.repository` | `Repository<A, ID>` | 聚合仓储契约，只接收和返回聚合根；`remove` 默认显式抛出 `UnsupportedOperationException` |
| `com.chaos.domain.specification` | `Specification<T>` | 可组合的业务规则 |
| `com.chaos.domain.service` | `DomainService` | 跨聚合领域服务的标记接口 |
| `com.chaos.domain.event` | `IntegrationEvent` | 跨服务集成事件契约，由 `*-api` 发布、经 Outbox 投递 |

## 依赖方式

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-domain</artifactId>
</dependency>
```

## 配置

无。

## 注意事项

- 领域层只依赖本模块与 `chaos-core`，不引入 Spring、MyBatis、Redis、MQ。`DddArchitectureAssertions` 会校验这一点。
- 集成事件放在服务的 `*-api` 模块，作为对外契约；领域事件只在服务内部流转。
