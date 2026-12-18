# DDD 领域驱动与六边形架构开发规范

本文定义基于 `chaos-framework` 构建复杂核心域微服务时的 **DDD（Domain-Driven Design）+ Clean / Hexagonal Architecture（整洁/六边形架构）** 标准研发规范。
包结构、依赖方向、读写分离、领域枚举、装配位置与协作方式的强制规则以 [业务服务架构规范](../standards/service-architecture-standards.md) 为准，本文侧重讲解与示例。

> [!TIP]
> 并非所有服务都必须采用 DDD。简单配置管理、字典报表与纯 CRUD 服务请直接采用 [传统分层 CRUD 开发规范](layered-development-guide.md)；核心交易、计费结算、履约调度等高业务复杂度服务推荐使用本规范。

---

## 1. 标准四层包结构与依赖方向

业务微服务以限界上下文（Bounded Context）为单位组织代码，根包下严格划分为四层：

```text
com.acme.trade
├── interfaces                        接口层（Driving Adapters：REST Controller、MQ Consumer、定时任务入口）
│   ├── rest
│   │   ├── TradeOrderController.java
│   │   ├── request/                  入参校验对象（*Request，使用 Jakarta Validation + @Schema）
│   │   └── response/                 出参视图对象（*Response，支持 @Sensitive 脱敏注解）
│   ├── messaging/                    MQ / 集成事件监听器（*Listener，按事件 ID 幂等，先转换为本地 *Command）
│   └── facade/                       门面实现（*FacadeImpl，仅多业务包服务：兄弟业务包的进程内入口，只做类型转换）
├── application                       应用层（用例编排、事务边界、数据权限、CQRS、事件中继）
│   ├── service/                      应用服务（TradeOrderApplicationService，不直接放在 application 根下；包内内部协作类须为包私有，不建 application/support）
│   ├── command/                      写命令（*Command，禁止反向依赖 application/service）
│   ├── query/                        读查询（*Query、*PageQuery，禁止反向依赖 application/service）
│   ├── result/                       应用层输出模型（*Result，禁止反向依赖 application/service）
│   └── port/                         出站端口，按职责命名：读侧查询（TradeOrderQueries）、非聚合持久化写端口（*Store/*Log/*Ledger，禁收 *Result 入参）、外部服务（如 OrderPlacement）
├── domain                            领域层（纯 Java 业务核心，零 Spring/MyBatis/Redis/MQ 依赖）
│   ├── model/                        领域模型：一个聚合一个子包，只放聚合根和它自己的枚举、值对象、规约
│   │   ├── tradeorder/
│   │   │   ├── TradeOrder.java       聚合根（继承 AggregateRoot<ID>）
│   │   │   ├── OrderNo.java          强类型标识符或值对象（实现 Identifier<String> / ValueObject）
│   │   │   ├── TradeOrderStatus.java 领域状态枚举（领域自己定义的协作接口如 PasswordHasher 也放在所属聚合子包）
│   │   │   └── spec/                 业务规约（实现 Specification<TradeOrder>）
│   │   └── shared/                   多个聚合共用的值对象（如 Money），按需创建
│   ├── repository/                   聚合写仓储（TradeOrderRepository extends Repository<TradeOrder, Long>，只有 save/findById/remove，不含分页与读视图）
│   └── event/                        领域事件（TradeOrderCreatedEvent，实现 DomainEvent）
└── infrastructure                    基础设施层（Driven Adapters：MyBatis-Plus、Redis、Kafka、Feign 实现）
    ├── config/                       本上下文的 Spring @Configuration 装配
    ├── persistence
    │   ├── po/                       数据库表映射对象（*PO extends BaseEntity，含 @Version 乐观锁）
    │   ├── mapper/                   MyBatis Mapper（*Mapper extends BaseMapper<*PO>）
    │   ├── converter/                聚合根 <-> PO 双向转换、PO -> *Result 投影（*Converter）
    │   ├── repository/               TradeOrderRepositoryImpl（聚合写仓储实现）
    │   ├── query/                    TradeOrderQueriesImpl（读端口实现）
    │   └── store/                    TradeOrderAuditStoreImpl（非聚合写端口实现，标注 @Repository，Mapper 不直接继承端口）
    ├── client/adapter/               外部服务防腐层适配器（*Adapter 实现 application/port 的远程端口，外部 *-api 类型不出此包）
    └── messaging/                    消息发布、IntegrationEventConverter
```

```mermaid
flowchart TB
    Interfaces["interfaces 接口层<br/>REST / Consumer / Job"] --> Application["application 应用层<br/>Transaction / CQRS / Outbox"]
    Application --> Domain["domain 领域层<br/>AggregateRoot / ValueObject / DomainEvent / Repository Port"]
    Infrastructure["infrastructure 基础设施层<br/>MyBatis PO / Redis / Kafka / ACL"] --> Application
    Infrastructure --> Domain
```

**强约束规则**（完整列表与守护断言见 [架构规范](../standards/service-architecture-standards.md)，`DddArchitectureAssertions.assertLayeredArchitecture` 默认检查）：
1. `domain` 禁止依赖 Spring、MyBatis、Servlet、JPA 及本上下文的 `application` / `interfaces` / `infrastructure`，禁止 `*PO`、`*DTO`、`*Mapper` 等技术后缀；`domain/model` 根下不放类型。
2. `domain/repository` 只放继承 `Repository<A, ID>` 的聚合写仓储，不出现分页与 `*Result`；读查询放 `application/port/*Queries`，写、读实现分属 `persistence/repository/*RepositoryImpl` 与 `persistence/query/*QueriesImpl`；`application/port` 端口按职责命名，不使用 `Port` / `Repository` 后缀。
3. `application` 禁止依赖 `infrastructure` / `interfaces`；`interfaces` 与 `persistence/po` 禁止依赖 `domain`；`*Result` 字段不使用领域枚举。
4. `@Configuration` 只放在 `infrastructure/config`；`Controller` 禁止内嵌声明 `record`，`ApplicationService` 仅允许内嵌声明类内 `private record`（禁止非 `private` 嵌套 `record`）。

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
- **读路径（Query）**：分页列表、详情与复杂多表投影通过 `Query<R>` + `QueryHandler<Q, R>`（由 `QueryBus` 路由）或 `application/port` 下的 `OrderQueries` 直接映射为只读 `*Result`，无需还原聚合根；实现 `OrderQueriesImpl` 放在 `infrastructure/persistence/query`。领域层 `OrderRepository` 只负责聚合写入，不承载 `page(...)` 等读方法。
- **非聚合持久化写路径（`*Store` / `*Log` 等）**：仅承接只追加审计/历史日志、大基数关联表、技术性副作用（幂等/行锁/台账/计数）及派生汇总刷新，定义在 `application/port` 并由 `infrastructure/persistence/store/*Impl` 实现。端口内仅可保留同事务写路径所需的读方法（如加锁加载、写后重算、状态恢复），列表/计数/占用等只读查询一律归入 `*Queries`（完整边界与父聚合乐观锁说明见 [架构规范第 3 节](../standards/service-architecture-standards.md#3-读写分离)）。

### 3.2 领域枚举不要直接暴露到接口层和表映射

聚合里的状态、类型枚举（如 `OrderStatus`）只在领域层和应用层内部使用：

- **接口层**：`*Response` 字段使用 `String` 编码，由 `Response.from(result)` 显式转换；跨服务契约在 `*-api` DTO 中以 `String` 加 `STATUS_*` 常量发布取值；不要把领域枚举直接序列化给调用方。
- **表映射**：`*PO` 存储稳定的业务编码（如 `String`/`Integer` 的 `code`），由 `*Converter` 在 PO 与领域枚举之间映射；不要用枚举的 `name()`/`ordinal()` 直接落库。

原因：领域枚举会随业务演进重命名或调整顺序。直接暴露时，重命名一个常量就会改变对外 API 的取值，破坏调用方；直接落库时，重命名或调整顺序会让已存储的数据无法解析。
应用层 `*Result` 同样以 `String` 编码输出状态（如 `order.status().code()`），由架构测试守护（[架构规范第 4 节](../standards/service-architecture-standards.md#4-领域枚举不外泄)）。

### 3.3 领域事件 vs 跨服务集成事件
- **进程内领域事件（`DomainEvent`）**：同一个限界上下文内部解耦（使用 `DomainEventPublisher`；默认 `publish(...)` 提交后派发，状态历史/审计等要求同事务原子一致的监听器使用 `publishInTransaction(...)`）。
- **跨服务集成事件（`IntegrationEvent` + Outbox）**：跨微服务最终一致性通信必须经由 `OutboxIntegrationEventRelay` 或 `OutboxPublisher` 在业务数据库同一事务中写入 `chaos_mq_outbox` 表，严禁在事务内同步直发外部 MQ。

### 3.4 分布式长事务 Saga 编排（`com.chaos.process.saga`）
跨多个微服务的正向编排与逆向冲正可使用 `SagaCoordinator` 定义有序 `SagaStep`，任一步骤失败时按逆序幂等执行已完成步骤的补偿动作，并产出结构化 `SagaExecutionResult`。

---

## 4. 自动化架构守护单测模板

每个 DDD 业务服务均应在 `src/test/java` 中放置如下架构门禁测试（多业务包服务、按需规则见 [架构规范第 11 节](../standards/service-architecture-standards.md#11-架构测试接入)）：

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
