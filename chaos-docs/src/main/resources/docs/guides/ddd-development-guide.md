# DDD 领域驱动与六边形架构开发规范

本文定义基于 `chaos-framework` 构建复杂核心域微服务时的 **DDD（Domain-Driven Design）+ Clean / Hexagonal Architecture（整洁/六边形架构）** 标准研发规范。

> [!TIP]
> 并非所有服务都必须采用 DDD。简单配置管理、字典报表与纯 CRUD 服务请直接采用 [传统分层 CRUD 开发规范](layered-development-guide.md)；核心交易、计费结算、履约调度等高业务复杂度服务推荐使用本规范。

---

## 1. 标准四层包结构与依赖方向

业务微服务以限界上下文（Bounded Context）为单位组织代码，根包下严格划分为四层：

```text
com.acme.trade
├── interfaces                        接口层（Driving Adapters：REST Controller、MQ Consumer、定时任务入口）
│   └── rest
│       ├── TradeOrderController.java
│       ├── request/                  入参校验对象（*Request，使用 Jakarta Validation + @Schema）
│       └── response/                 出参视图对象（*Response，支持 @Sensitive 脱敏注解）
├── application                       应用层（用例编排、事务边界、数据权限、CQRS、事件中继）
│   ├── TradeOrderApplicationService.java
│   ├── command/                      写命令与可选 CommandHandler（*Command）
│   ├── query/                        读查询与可选 QueryHandler（*Query）
│   ├── result/                       应用层输出模型（*Result）
│   └── port/                         出站查询/外部服务端口（*QueryRepository / *Port）
├── domain                            领域层（纯 Java 业务核心，零 Spring/MyBatis/Redis/MQ 依赖）
│   ├── TradeOrder.java               聚合根（继承 AggregateRoot<ID>）
│   ├── OrderNo.java                  强类型标识符或值对象（实现 Identifier<String> / ValueObject）
│   ├── TradeOrderStatus.java         领域状态枚举
│   ├── TradeOrderCreatedEvent.java   领域事件（实现 DomainEvent）
│   ├── TradeOrderRepository.java     写模型仓储端口（继承或遵循 Repository<TradeOrder, Long>）
│   └── spec/                         业务规约（实现 Specification<TradeOrder>）
└── infrastructure                    基础设施层（Driven Adapters：MyBatis-Plus、Redis、Kafka、Feign 实现）
    ├── persistence
    │   ├── po/                       数据库表映射对象（*PO extends BaseEntity，含 @Version 乐观锁）
    │   ├── mapper/                   MyBatis Mapper（*Mapper extends BaseMapper<*PO>）
    │   ├── converter/                聚合根 <-> PO 双向转换器（*Converter）
    │   └── repository/               仓储适配器实现（*RepositoryImpl）
    └── client/                       外部防腐层适配器（ACL Adapter）
```

```mermaid
flowchart TB
    Interfaces["interfaces 接口层<br/>REST / Consumer / Job"] --> Application["application 应用层<br/>Transaction / CQRS / Outbox"]
    Application --> Domain["domain 领域层<br/>AggregateRoot / ValueObject / DomainEvent / Repository Port"]
    Infrastructure["infrastructure 基础设施层<br/>MyBatis PO / Redis / Kafka / ACL"] --> Application
    Infrastructure --> Domain
```

**强约束规则（由 `chaos-test-support` 的 `DddArchitectureAssertions` 自动守护）**：
1. `domain` 包禁止出现任何 `org.springframework.*`、`com.baomidou.*`、`jakarta.persistence.*`、`jakarta.servlet.*` import，禁止出现 `*PO`、`*DO`、`*DTO`、`*Mapper` 等技术后缀。
2. `interfaces` 包禁止跨层直接 import `infrastructure` 包中的 `*PO` 或 `*Mapper`。
3. `Controller` 与 `ApplicationService` 禁止内嵌声明 `record` 形式的 `Request/Response/Command/Query/Result`。

---

## 2. 领域层战术建模基石（`chaos-domain`）

| 战术构造块 | 框架基类 / 接口 | 核心职责与使用要点 |
| --- | --- | --- |
| 实体 | `com.chaos.domain.model.Entity<ID>` | 按业务标识 `id()` 判定相等性，而非内存引用或可变属性 |
| 值对象 | `com.chaos.domain.model.ValueObject` | 不可变（推荐 Java `record`），按全量值属性相等，构造期自校验 |
| 强类型 ID | `com.chaos.domain.model.Identifier<T>` | 消除原始类型偏执（如误传 `buyerId` 到 `orderId` 参数位） |
| 聚合根 | `com.chaos.domain.model.AggregateRoot<ID>` | 封装状态机不变量、维护乐观锁 `version()`、通过 `registerEvent` / `pullDomainEvents()` 管理领域事件 |
| 业务规约 | `com.chaos.domain.specification.Specification<T>` | 支持 `and` / `or` / `not` 组合复杂业务准入条件 |
| 领域服务 | `com.chaos.domain.service.DomainService` | 跨多个聚合协同计算的纯领域逻辑标记契约 |
| 仓储端口 | `com.chaos.domain.repository.Repository<A, ID>` | 仅面向聚合根提供 `save` / `findById` / `remove`，不暴露分页读视图 |

### 富领域模型示例（拒绝贫血模型）

```java
public class Order extends AggregateRoot<Long> {

    public void pay() {
        if (this.status != OrderStatus.CREATED) {
            throw new DomainException("仅待支付订单允许执行支付，当前状态: " + this.status);
        }
        this.status = OrderStatus.PAID;
    }
}
```

---

## 3. 应用层：CQRS、领域事件与集成事件 Outbox

### 3.1 按需启用轻量 CQRS（`com.chaos.service.cqrs`）
- **写路径（Command）**：修改业务状态的操作通过 `Command<R>` + `CommandHandler<C, R>`（由 `CommandBus` 路由）或 `ApplicationService` 执行，加载完整聚合根并在同一本地事务内落库。
- **读路径（Query）**：分页列表与复杂多表投影通过 `Query<R>` + `QueryHandler<Q, R>`（由 `QueryBus` 路由）或独立 `OrderQueryRepository` 直接映射为只读 `*Result`，无需还原聚合根。

### 3.2 领域事件 vs 跨服务集成事件
- **进程内领域事件（`DomainEvent`）**：同一个限界上下文内部解耦（使用 `DomainEventPublisher`）。
- **跨服务集成事件（`IntegrationEvent` + Outbox）**：跨微服务最终一致性通信必须经由 `OutboxIntegrationEventRelay` 或 `OutboxPublisher` 在业务数据库同一事务中写入 `chaos_mq_outbox` 表，严禁在事务内同步直发外部 MQ。

### 3.3 分布式长事务 Saga 编排（`com.chaos.process.saga`）
跨多个微服务的正向编排与逆向冲正可使用 `SagaCoordinator` 定义有序 `SagaStep`，任一步骤失败时按逆序幂等执行已完成步骤的补偿动作，并产出结构化 `SagaExecutionResult`。

---

## 4. 自动化架构守护单测模板

每个 DDD 业务服务均应在 `src/test/java` 中放置如下 5 行架构门禁测试：

```java
class TradeArchitectureTest {

    @Test
    void shouldFollowDddLayeringConventions() {
        DddArchitectureAssertions.assertLayeredArchitecture(
                Path.of("src/main/java"),
                "com.acme.trade");
    }
}
```
