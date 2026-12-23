# 业务服务架构规范

本文是基于 Chaos Framework 的业务服务**包结构、分层依赖、读写分离与模块/服务协作**的唯一权威规范。
[开发规范](development-standards.md) 的第 3 节只保留摘要，
[DDD 开发规范](../guides/ddd-development-guide.md)、[传统分层开发规范](../guides/layered-development-guide.md) 与
[跨服务调用与同服务模块协作](../guides/service-and-module-communication.md) 讲解用法和示例，与本文冲突时以本文为准。

**强度约定**：**必须** / **禁止** 为强制要求；**建议** 为默认做法，偏离需在设计文档说明理由。
“守护”标注自动检查该规则的断言（均在 `chaos-test-support` 的 `com.chaos.test.architecture` 包）：

- **默认门禁**：`DddArchitectureAssertions.assertLayeredArchitecture`（下称 `DDD`）、`assertModularBoundaries`（`DDD-模块`）、
  `LayeredArchitectureAssertions.assertFourTierStructure`（`LAYERED`）、`assertSiblingModuleBoundaries`（`LAYERED-模块`）。
  `chaos create project`、archetype 与 `chaos generate` 的产物默认满足。
- **按需（opt-in）规则**：更严格，需要在服务的架构测试中显式调用，见第 9 节。

参考实现：`chaos-examples/example-order`（DDD 单业务包 + `order-api`）、`example-mall`（DDD 多业务包 + 门面 + 远程调用）、
`example-crm`（LAYERED 多业务包 + 远程调用）、archetype `chaos-archetype-web-service` 与 `chaos-codegen` 输出。

---

## 1. 总体约定

1. **必须** 根包为 `com.<公司>.<服务>`；同一服务内按业务能力划分顶层业务包（如 `mall.inventory`、`mall.checkout`），
   每个业务包内部再分层。只有一个业务能力的服务，根包本身就是业务包。
   DDD 多业务包服务的根包下，除业务包和启动类外只允许 `shared`（第 7 节）与 `config`（第 5 节）。
2. **必须** 同一服务只使用一种风格（DDD 或 LAYERED），并在服务设计文档写明理由。
3. **必须** 每个服务最多两个 Maven 模块：`<域>-api`（对外契约，可选）与 `<域>-server`；业务包之间的隔离靠包与架构测试，不拆 Maven 子模块。

## 2. DDD 包结构

```text
<业务包>
├── interfaces                     入站适配器
│   ├── rest/                      *Controller
│   │   ├── request/               *Request
│   │   └── response/              *Response
│   ├── messaging/                 *Listener（MQ / 集成事件消费入口）
│   └── facade/                    *FacadeImpl（兄弟业务包进程内调用的入口，仅多业务包服务）
├── application                    用例编排、事务边界
│   ├── service/                   *ApplicationService（唯一公开入口；包内内部协作类须为包私有）
│   ├── command/                   *Command
│   ├── query/                     *Query、*PageQuery
│   ├── result/                    *Result
│   └── port/                      出站端口，按职责命名：*Queries（读端口）、*Store/*Log/*Ledger（非聚合持久化写端口）、OrderPlacement、SessionRevoker 等
│       └── dto/                   端口自有的 *DTO（远程结果的本地表示）
├── domain                         纯业务核心
│   ├── model/
│   │   ├── <聚合名小写>/          聚合根 + 它自己的枚举、值对象、强类型 ID、规约
│   │   └── shared/                多个聚合共用的值对象（按需）
│   ├── repository/                *Repository（聚合写仓储）
│   └── event/                     *Event（领域事件）
├── infrastructure                 出站适配器
│   ├── config/                    本业务包的 Spring @Configuration
│   ├── persistence/
│   │   ├── po/                    *PO
│   │   ├── mapper/                *Mapper
│   │   ├── converter/             *Converter（聚合 <-> PO、PO -> *Result）
│   │   ├── repository/            *RepositoryImpl（聚合写仓储实现）
│   │   ├── query/                 *QueriesImpl（读端口实现）
│   │   └── store/                 *Impl（非聚合写端口持久化实现，标注 @Repository）
│   ├── client/                    远程调用：adapter/*Adapter（实现 application/port 的远程端口）
│   └── messaging/                 消息发布、IntegrationEventConverter
└── facade                         仅多业务包服务：对兄弟业务包公开的门面（第 7 节）
```

1. **必须** 领域模型按聚合分子包 `domain/model/<聚合名小写>/`，聚合的枚举、值对象、规约与聚合根放在一起；`domain/model` 根下不放类型。
   守护：`DDD`。理由：枚举、值对象属于某个聚合，跟着聚合走才能一眼看出归属；平铺时多个聚合的类型混在一起，聚合边界不可见。
2. **必须** 仓储与事件按类型放在 `domain/repository`、`domain/event`，不放进聚合子包。守护：`DDD`（`*Repository`、`*Event` 后缀）。
   理由：仓储是端口、事件是对外发布的事实，二者被应用层和基础设施层按类型查找；按类型集中便于审查“这个上下文对外暴露了哪些仓储和事件”。
3. **禁止** 领域层依赖 Spring、MyBatis、Servlet、JPA，以及本业务包的 `application`、`interfaces`、`infrastructure`；
   领域类型不使用 `*PO`、`*DTO`、`*Command`、`*Result`、`*Mapper` 等技术后缀。守护：`DDD`。
4. **禁止** 应用层依赖本业务包的 `infrastructure` 与 `interfaces`；需要外部能力时在 `application/port` 定义端口，由基础设施实现。守护：`DDD`。
5. **禁止** 接口层依赖 `infrastructure`（含 `*PO`、`*Mapper`）与 `domain`；Controller、`*FacadeImpl` 只调用应用服务。守护：`DDD`。
6. **禁止** 在 Controller 内嵌声明 `record`，亦**禁止**在 ApplicationService 内嵌声明非 `private` `record`；Request / Response / Command / Query / Result 各自独立成文件，仅限单个 ApplicationService 内部使用的临时载体可声明为类内 `private record`。守护：`DDD`。
7. **必须** 出站端口按职责命名，说明它做什么，而不是它在架构里的角色：读端口 `*Queries`（`OrderQueries`），非聚合持久化写端口按具体语义命名（`*Store`、`*Log`、`*Ledger`、`*Counter` 等），其他外部能力用
   “对象 + 动作”的名词（`OrderPlacement`、`SessionRevoker`、`TenantStatusPublisher`）；**禁止** 使用 `*Port`、`*Repository`、`*Impl` 后缀。
   守护：`DDD`。理由：端口已经在 `port` 包里，`Port` 后缀不提供新信息；`Repository` 专指聚合的集合（§3），读投影与非聚合台账/审计表不是聚合。
8. **必须** `application/port` 下的端口只能由 `infrastructure` 层实现（非聚合持久化实现位于 `infrastructure/persistence/store/*Impl`，标注 `@Repository`），**禁止** 在 `application/service` 实现端口或由 `infrastructure/persistence/mapper/*Mapper` 直接继承端口接口。唯一例外是多业务包服务根 `config` 的跨包桥接（§5.4）。守护：opt-in `assertApplicationPortsImplementedOnlyInInfrastructure`、`assertStrictPackageConventions`。
9. **必须** `application/port` 下非查询端口（非 `*Queries`）**禁止** 接收 `application/result/*Result` 读模型作为写入入参，须使用 `*Command` 或显式标量参数（读/返回路径允许返回 `*Result`；`application/importexport/port/*ExportWriter` 导出写出端口豁免）。守护：opt-in `assertWritePortsDoNotAcceptApplicationResults`。
10. **必须** `application/service` 仅将 `*ApplicationService` 暴露为 `public` 入口；禁止另建 `application/support` 杂物包，仅限单个服务使用的临时载体可内联为类内 `private record`，跨两个及以上同包服务复用的内部协作类与载体须声明为**包私有**；`application/{command,query,result}` **禁止** 反向依赖 `application/service`（枚举解析归位领域枚举 `fromCode(...)`，映射归位 `Command.toDomain()` / `Result.from(...)`）。守护：opt-in `assertStrictPackageConventions`、`assertApplicationServiceHelpersArePackagePrivate`、`assertApplicationContractsDoNotDependOnServices`。
11. **建议** 属于领域概念的协作接口（如密码哈希 `PasswordHasher`）定义在使用它的聚合子包 `domain/model/<聚合>/`，由基础设施实现，
    而不是放进 `application/port`：`application/port` 放的是应用层编排用到的外部集成与非聚合读写端口（读模型、审计/台账持久化、远程服务、消息发布）。

## 3. 读写分离

1. **必须** 聚合写仓储 `domain/repository/*Repository` 继承 `com.chaos.domain.repository.Repository<A, ID>`，只有
   `save` / `findById` / `remove` 及按业务键加载聚合的方法；**禁止** 出现分页、`PageResult`、`PageQuery`、`*Result`、`*DTO`、`*Response`、`*VO`。守护：`DDD`。
2. **必须** 列表、分页、详情等读场景走 `application/port/*Queries`，直接返回 `*Result` / `PageResult<*Result>`，不还原聚合根；
   **禁止** 把读查询放在 `domain/repository`。守护：`DDD`。
3. **必须** 写仓储实现 `persistence/repository/*RepositoryImpl` 与读端口实现 `persistence/query/*QueriesImpl` 是两个类（可共享同一个 Mapper），
   **禁止** 一个类同时实现两者。守护：`DDD`。
4. **建议** 读写共用同一张表；只有读模型与写模型差异显著（多表宽表投影、搜索引擎、独立报表库）时才建独立读模型存储或投影，
   并在设计文档说明同步方式与延迟。
5. **非聚合持久化写端口（`*Store` / `*Log` / `*Ledger` / `*Counter` / `*Refresher`）的边界**：
   - **允许绕开聚合根直接写入的四类场景**：（1）只追加的审计日志、状态历史与操作流水；（2）大基数关联/关系表（存在跨聚合数据库唯一约束或按主表批量释放）；（3）技术性副作用（幂等状态机、行锁控制、发号台账、计数器、外部文件元状态）；（4）由主数据派生的汇总/统计刷新。**注意**：若关联表写入后仍需在同一事务内更新父聚合根的汇总字段并经由乐观锁落库，则拆出 `*Store` **不会**降低父表行锁/乐观锁竞争，其主要收益是避免每次加载整组关联集合，以及借助数据库唯一索引执行跨聚合唯一性校验。
   - **允许与禁止保留的读方法**：`*Store` / `*Log` 仅允许保留服务于**同一事务写路径**的读方法（如 `lock*` 加锁加载、写后重算如 `sumActiveAmount`、状态恢复如 `findStatusBefore`、受锁保护的快照读取或写前 upsert/diff 查找）；**禁止**在其中保留面向界面/接口的列表、分页、详情查询、批量计数（`countActiveBy*`）以及与 `*Queries` / `*UsageQueries` 重叠的引用占用查询，此类只读方法须迁入 `application/port/*Queries`。
   - **后缀语义区分**：只追加的审计/状态/操作记录优先用 `*Log`；需要更新或行锁控制的非聚合持久化用 `*Store`；幂等/分配流水台账用 `*Ledger`；计数与派生刷新分别用 `*Counter`、`*Refresher`。**禁止**仅把历史 `*Repository` 改名为 `*Store` 却把列表查询方法与“仓储”注释一并留存。

```java
// 正确：写仓储只面向聚合
public interface OrderRepository extends Repository<Order, Long> {
}

// 错误：写仓储承载分页读视图
public interface OrderRepository extends Repository<Order, Long> {
    PageResult<OrderResult> page(OrderPageQuery query);   // 应放到 application/port/OrderQueries
}
```

## 4. 领域枚举不外泄

1. **禁止** 领域枚举（如 `OrderStatus`）出现在 `*Response`、`*Request` 与 `*PO` 中：接口层与 `persistence/po` 不 import 领域层。守护：`DDD`。
2. **必须** `*Result` 的状态、类型字段使用稳定编码 `String`（如 `order.status().code()`），**禁止** 用领域枚举作为 `*Result` 字段类型。守护：`DDD`。
3. **必须** `*PO` 保存稳定业务编码，由 `persistence/converter/*Converter` 在编码与领域枚举之间映射；**禁止** 依赖 `name()` / `ordinal()` 落库。
4. **必须** 跨服务契约中的编码在 `*-api` DTO 中以 `STATUS_*` 常量发布全部合法取值（第 8 节）。

理由：领域枚举随业务演进而重命名、调整顺序。直接暴露时，改一个常量名就改变了对外 API 取值、破坏调用方；直接落库时，已存储的数据无法再解析。

```java
// 正确：Result 输出编码，Converter 负责映射
public record OrderResult(Long id, String orderNo, String status) { }
orderPO.setStatus(order.status().code());
OrderStatus status = OrderStatus.fromCode(orderPO.getStatus());

// 错误
public record OrderResponse(Long id, OrderStatus status) { }
```

## 5. Spring 装配位置

1. **必须** 业务包的 `@Configuration` 放在本业务包 `infrastructure/config`（LAYERED：本业务包 `config`）。守护：`DDD`、`LAYERED`。
2. **必须** 只有多业务包服务中真正服务级的装配（如 `TenantStatusProvider`、服务间令牌、全局拦截器）才放在服务根包 `config`，
   并在类 Javadoc 说明为什么不属于任何业务包。单业务包服务不建根 `config`。
3. **建议** 配置类命名 `*Configuration`，配置属性 `*Properties` 与使用它的配置类放在一起。
4. **可以** 由根 `config` 实现某个业务包的端口，用来桥接其他业务包的门面，**仅限**直接依赖会造成反向依赖或循环的情况
   （如底层 `org` 需要知道上层 `user` 计算出的数据范围），并在类 Javadoc 写明桥接了哪些业务包。能放进业务包
   `infrastructure` 的实现**禁止**放到这里。
5. **禁止** 业务包依赖根 `config`：装配层知道所有业务包，反过来依赖它会让业务包之间隐性耦合。公共代码放 `shared`（§7.9）。
   守护：opt-in `assertRootPackagesDoNotCoupleModules`。

## 6. 依赖方向

```text
interfaces ──▶ application ──▶ domain ◀── infrastructure
                    ▲                          │
                    └──── application/port ◀───┘   （基础设施实现应用层端口与领域仓储）
```

| 层 | 可以依赖 | 禁止依赖 |
| --- | --- | --- |
| `interfaces` | 本包 `application`、本包 `facade`（`*FacadeImpl` 实现门面）；框架 Web/安全注解 | 本包 `domain`、`infrastructure` |
| `application` | 本包 `domain`、`application`；兄弟业务包 `facade`；框架 `chaos-service` 等 | 本包 `infrastructure`、`interfaces`；外部 `*-api` 类型 |
| `domain` | `chaos-domain`、`chaos-core`、JDK | Spring、MyBatis、Servlet、JPA；本包其余三层 |
| `infrastructure` | 本包 `domain`、`application`（端口、Result）；外部 `*-api`（仅 `client`、`config`） | 本包 `interfaces` |
| `facade` | 只依赖自身的 `command` / `dto` / `event` | 本包任何内部层 |

## 7. 同服务跨业务包协作（模块化单体，DDD）

1. **必须** 业务包只通过 `facade` 对外：根下 `*Facade` 接口，`facade/command/*Command`、`facade/dto/*DTO`、`facade/event/*Event`。
2. **必须** 其他业务包只依赖对方的 `facade`，**禁止** import 对方 `domain`、`application`、`infrastructure`（守护：`DDD-模块`），
   也不依赖对方 `interfaces`（守护：opt-in `assertCrossModuleAccessOnlyViaFacade`）。
3. **必须** `facade` 只引用自身类型，**禁止** 在门面签名中暴露本包聚合、Result 或 PO。守护：opt-in `assertCrossModuleAccessOnlyViaFacade`。
4. **必须** 门面实现 `*FacadeImpl` 放在本包 `interfaces/facade`：它和 Controller 一样是入站适配器，只做门面类型与应用层
   `*Command` / `*Result` 之间的转换，然后调用应用服务的公开方法；业务规则与事务边界只在应用服务里，应用服务不认识门面类型。
   守护：opt-in `assertCrossModuleAccessOnlyViaFacade`（位置）、`assertLayeredArchitecture`（不依赖领域层）。
   理由：HTTP 与进程内调用两种入口对称，应用服务只有一套 API；门面方法的事务由应用服务的 `@Transactional`（默认 `REQUIRED`）
   决定，调用方有事务就加入，没有就自己开，不依赖调用方。
5. **必须** 门面调用是进程内同步调用，可与调用方共享本地事务；业务包之间**不共享**聚合与表，各自的仓储只访问自己的表。
6. **必须** 跨业务包异步协作发布 `facade/event/*Event`（经 `DomainEventPublisher`），兄弟包监听；订阅可被补偿动作的事件时同时订阅其补偿事件。
7. **必须** 业务包之间单向依赖、无环；在架构测试中按层级写出禁止的反向依赖。
8. **建议** 一个事务只改一个业务包的聚合；跨业务包的同步写（如开通租户时同时创建管理员角色和账号）要在服务设计文档写明理由，
   并说明将来拆分服务时改成事件驱动 + 补偿的代价。
9. **必须** 多个业务包共用、又不属于其中任何一个的代码（平台权限检查、指标、定时任务执行方式、共用校验规则等）放在根包 `shared`；
   **禁止** `shared` 依赖任何业务包或根 `config`，**禁止** 放入只有一个业务包使用的代码和业务规则。
   守护：opt-in `assertRootPackagesDoNotCoupleModules`。不同于 `domain/model/shared`：后者是一个业务包内多个聚合共用的值对象。
10. **必须** 每个业务包都具备 `interfaces`、`application`、`domain`、`infrastructure` 四层，简单的业务包也不省略领域层。
    守护：opt-in `assertModulesHaveFourLayers`。没有持久化或入站接口的业务包（如纯计算的演示模块）不启用该断言，并在设计文档说明。

```java
// 正确：checkout 只认识 inventory 的门面
import com.acme.mall.inventory.facade.InventoryFacade;
import com.acme.mall.inventory.facade.command.ReserveStockCommand;

// 错误：穿透到兄弟包内部
import com.acme.mall.inventory.domain.model.skuinventory.SkuInventory;
```

## 8. 跨服务调用

**提供方**

1. **必须** 对外提供调用的服务发布 `<域>-api` 模块：`dto/*DTO`、`request/*ApiRequest`、`error/*ErrorCode`、`event/*IntegrationEvent`，
   以及**唯一的 HTTP 契约** `client/*HttpApi`（`@HttpExchange` 接口）。不含实现类，依赖只有 `chaos-core`（集成事件加 `chaos-domain`）、校验注解与 optional 的 OpenFeign。
2. **必须** 需要 OpenFeign 时，`*ApiClient`（`@FeignClient`）与 `*HttpApi` 方法、路径、参数逐一一致，且全部为抽象方法；
   由提供方契约测试守护（参考 `OrderApiContractTest`：比对两份声明并校验服务端 Controller 确实提供这些接口）。
3. **必须** 枚举语义字段以 `String` 传输并发布 `STATUS_*` 常量；错误码与集成事件发布后只能向后兼容地新增。

**消费方**

4. **必须** 只依赖对方 `*-api`，**禁止** 依赖对方 `*-server`；消费方不再自行声明对方的 HTTP 接口，用 `ServiceRestClients#createProxy` 为 `*HttpApi` 生成代理或使用 `*ApiClient`。
5. **必须** DDD：在 `application/port` 定义按职责命名的端口（如 `OrderPlacement`）与 `port/dto/*DTO`，适配器放 `infrastructure/client/adapter`；
   LAYERED：在 `client` 定义 `*Client` 接口与本地 DTO（`client/dto`），实现放 `client/impl`。
6. **禁止** 外部 `*-api` 类型离开适配器（防腐层）：只允许出现在 DDD 的 `infrastructure/client`、`infrastructure/config`、`interfaces/messaging`，
   LAYERED 的 `client` 子包、`config`、`listener`。守护：opt-in `assertExternalApiConfinedToAdapters` / `assertExternalApiConfinedToClientImplementations`。
7. **必须** 同一端口有多种实现（Feign / HttpExchange）时按配置属性 + `@ConditionalOnProperty` 选择，**禁止** `@Primary`。
   守护：opt-in `assertRemoteAdaptersSelectedByProperty` / `assertRemoteClientsSelectedByProperty`。
8. **必须** 适配器只做调用与转换，业务规则写在应用层 / 服务层；远程调用放在本地数据库事务之外。

**异步协作**

9. **必须** 跨服务事件是 `*-api` 中的 `*IntegrationEvent`，提供方经 `IntegrationEventConverter` + `OutboxIntegrationEventRelay`（LAYERED：`IntegrationEventPublisher`）在业务事务内写入 Outbox，**禁止** 在事务内直发 MQ。
10. **必须** 消费方监听器放在 DDD 的 `interfaces/messaging` 或 LAYERED 的 `listener`，以事件 ID 幂等（`IdempotentMessageConsumer`），
    先转换为本地 `*Command` / `*DTO` 再调用应用服务，集成事件类型不进入应用层。

## 9. LAYERED 包结构

```text
<业务包>
├── controller/        *Controller：参数校验、鉴权声明、DTO / VO 转换
├── service/           *Service 接口；对兄弟业务包公开的入口
│   └── impl/          *ServiceImpl
├── mapper/            *Mapper
├── entity/            *Entity（继承 BaseEntity）
├── model/
│   ├── dto/           *DTO（入参、对兄弟包公开）
│   ├── vo/            *VO（出参）
│   ├── query/         *Query、*PageQuery
│   ├── event/         *Event（进程内事件）
│   └── enums/         业务枚举（只在 service 内部使用，VO / Entity 存编码）
├── listener/          *Listener
├── client/            *Client 远程调用接口
│   ├── dto/           远程结果的本地 *DTO
│   └── impl/          *ClientImpl（Feign / HttpExchange 实现）与 *Converter（api DTO -> 本地 DTO）
└── config/            本业务包的 @Configuration
```

1. **必须** 各目录类型后缀如上（`controller`、`service`、`service/impl`、`mapper`、`entity`、`model/dto|vo|query|event`、`listener`）；`*DTO` / `*VO` 全大写。守护：`LAYERED`。
2. **禁止** Controller 直接依赖 `mapper` 或 `entity`。守护：`LAYERED`。
3. **必须** `@Configuration` 只放在本业务包 `config`（服务级装配放服务根 `config`）。守护：`LAYERED`。
4. **必须** 兄弟业务包只依赖对方 `service` 接口（不含 `service.impl`）与 `model.*`。守护：`LAYERED-模块`。
5. **必须** 外部 `*-api` 类型与 `@Primary` 规则同第 8 节。守护：opt-in。

## 10. 命名后缀

| 位置 | 后缀 | 示例 |
| --- | --- | --- |
| `interfaces/rest` | `*Controller` | `OrderController` |
| `interfaces/rest/request`、`response` | `*Request`、`*Response` | `CreateOrderRequest` |
| `interfaces/messaging` | `*Listener` | `OrderCreatedListener` |
| `interfaces/facade` | `*FacadeImpl` | `InventoryFacadeImpl` |
| `application/service` | `*ApplicationService` | `OrderApplicationService` |
| `application/command`、`query`、`result` | `*Command`、`*Query` / `*PageQuery`、`*Result` | `OrderPageQuery` |
| `application/port` | 读端口 `*Queries`；其他按职责命名，禁止 `*Port` / `*Repository` / `*Impl`；`port/dto/*DTO` | `OrderQueries`、`OrderPlacement` |
| `domain/model/<聚合>` | 业务名词，无技术后缀 | `Order`、`OrderStatus` |
| `domain/repository`、`domain/event` | `*Repository`、`*Event` | `OrderCreatedEvent` |
| `infrastructure/persistence` | `po/*PO`、`mapper/*Mapper`、`converter/*Converter`、`repository/*RepositoryImpl`、`query/*QueriesImpl`、`store/*Impl` | `OrderQueriesImpl`、`OrderAuditStoreImpl` |
| `infrastructure/client/adapter` | `*Adapter` | `FeignOrderRemoteAdapter` |
| `infrastructure/config` | `*Configuration`、`*Properties` | `CheckoutRemoteClientConfiguration` |
| `facade` | `*Facade`；`command/*Command`、`dto/*DTO`、`event/*Event` | `InventoryFacade` |
| `*-api` | `*DTO`、`*ApiRequest`、`*ErrorCode`、`*IntegrationEvent`、`*HttpApi`、`*ApiClient` | `OrderHttpApi` |
| LAYERED | `*Controller`、`*Service`、`*ServiceImpl`、`*Mapper`、`*Entity`、`*DTO`、`*VO`、`*Query`、`*Event`、`*Listener`、`*Client`、`*ClientImpl` | `CustomerServiceImpl`、`FeignOrderRemoteClientImpl` |

## 11. 架构测试接入

```java
class ArchitectureTest {

    private static final Path MAIN = Path.of("src/main/java");

    @Test
    void dddDefaults() {
        // 每个业务包一次；单业务包服务传服务根包
        DddArchitectureAssertions.assertLayeredArchitecture(MAIN, "com.acme.mall.checkout");
        DddArchitectureAssertions.assertModularBoundaries(MAIN, "com.acme.mall", List.of("inventory", "promotion", "checkout"));
    }

    @Test
    void dddOptIn() {
        DddArchitectureAssertions.assertCrossModuleAccessOnlyViaFacade(
                MAIN, "com.acme.mall", List.of("inventory", "promotion", "checkout"));
        DddArchitectureAssertions.assertRootPackagesDoNotCoupleModules(
                MAIN, "com.acme.mall", List.of("inventory", "promotion", "checkout"));
        DddArchitectureAssertions.assertModulesHaveFourLayers(
                MAIN, "com.acme.mall", List.of("inventory", "promotion", "checkout"));
        MapperSqlConventions.assertNoJdbcAccess(MAIN);
        DddArchitectureAssertions.assertExternalApiConfinedToAdapters(
                MAIN, "com.acme.mall.checkout", List.of("com.acme.order.api"));
        DddArchitectureAssertions.assertRemoteAdaptersSelectedByProperty(MAIN, "com.acme.mall.checkout");
        DddArchitectureAssertions.assertStrictPackageConventions(MAIN, "com.acme.mall");
        DddArchitectureAssertions.assertApplicationServicesHaveSingleConstructor(MAIN, "com.acme.mall");
        DddArchitectureAssertions.assertApplicationServicesDoNotReturnDomainModels(MAIN, "com.acme.mall");
        DddArchitectureAssertions.assertCollaboratorFieldsMatchTypeName(MAIN, "com.acme.mall");
        DddArchitectureAssertions.assertApplicationPortsImplementedOnlyInInfrastructure(MAIN, "com.acme.mall");
        DddArchitectureAssertions.assertWritePortsDoNotAcceptApplicationResults(MAIN, "com.acme.mall");
        DddArchitectureAssertions.assertApplicationContractsDoNotDependOnServices(MAIN, "com.acme.mall");
        DddArchitectureAssertions.assertApplicationServiceHelpersArePackagePrivate(MAIN, "com.acme.mall");
        DddArchitectureAssertions.assertResultsDoNotExposeDomainModels(MAIN, "com.acme.mall");
    }
}
```

| 规则 | 默认门禁 | 按需（opt-in） |
| --- | --- | --- |
| 分层依赖、领域纯净、聚合子包、仓储/事件后缀、端口命名（§2） | `assertLayeredArchitecture` | — |
| 读写分离（§3）、领域枚举不外泄（§4）、DDD 装配位置（§5） | `assertLayeredArchitecture` | — |
| 跨业务包不穿透内部层（§7.2） | `assertModularBoundaries` | — |
| 只经 facade、facade 自包含、`*FacadeImpl` 位置、内部层禁反向依赖本模块 facade（§7.2–7.4） | — | `assertCrossModuleAccessOnlyViaFacade` |
| `shared` 不依赖业务包、业务包不依赖根 `config`（§5.5、§7.9） | — | `assertRootPackagesDoNotCoupleModules` |
| 业务包四层完整（§7.10） | — | `assertModulesHaveFourLayers` |
| 不使用 Spring JDBC（开发规范 16.1） | — | `MapperSqlConventions.assertNoJdbcAccess` |
| 外部 `*-api` 类型只在适配器（§8.6） | — | `assertExternalApiConfinedToAdapters`、`assertExternalApiConfinedToClientImplementations` |
| 远程实现按属性选择、禁止 `@Primary`（§8.7） | — | `assertRemoteAdaptersSelectedByProperty`、`assertRemoteClientsSelectedByProperty` |
| 严格包收口与 `persistence/store/*Impl` 校验（§2.8、§2.10） | — | `assertStrictPackageConventions` |
| 应用服务单构造器、不返回领域模型、协作者字段与类型同名 | — | `assertApplicationServicesHaveSingleConstructor`、`assertApplicationServicesDoNotReturnDomainModels`、`assertCollaboratorFieldsMatchTypeName` |
| 端口仅在 `infrastructure`（非 Mapper）实现，根 `config` 桥接除外（§2.8、§5.4） | — | `assertApplicationPortsImplementedOnlyInInfrastructure` |
| 写端口禁收 `*Result` 读模型入参（§2.9） | — | `assertWritePortsDoNotAcceptApplicationResults` |
| `application/{command,query,result}` 禁反依赖 `application/service`（§2.10） | — | `assertApplicationContractsDoNotDependOnServices` |
| `application/service` 非 `*ApplicationService` 协作类须包私有（§2.10） | — | `assertApplicationServiceHelpersArePackagePrivate` |
| `application/result` 禁暴露 `domain.model.*` 值对象/聚合/枚举（§4） | — | `assertResultsDoNotExposeDomainModels` |
| LAYERED 结构、后缀、装配位置（§9） | `assertFourTierStructure` | — |
| LAYERED 兄弟包边界（§9.4） | `assertSiblingModuleBoundaries` | — |
| `*-api` HTTP 契约一致（§8.2）、监听幂等（§8.10）、业务包无环（§7.7） | — | 服务自己的契约测试 / 代码评审 |

按需规则默认不启用，是因为它们假设服务已采用 `*HttpApi` + 端口/适配器 + 按属性选择实现的完整形态；存量服务逐步改造后再打开。新服务**建议**从第一天起全部启用。
