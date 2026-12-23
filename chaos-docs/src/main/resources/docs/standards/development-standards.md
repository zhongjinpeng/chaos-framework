# 业务项目开发规范

适用于所有基于 Chaos Framework 的业务项目。目标是让不同团队、不同服务的代码结构、接口、错误码、日志与测试保持一致，
新人能在任意服务中按同一套约定定位代码。

**强度约定**：**必须** 为强制要求，违反时由测试、CI 或启动检查拦截，或在代码评审中驳回；**应当** 为默认要求，偏离需在设计文档中说明理由；
**可以** 为推荐做法。每条规则后的“守护”说明该规则由什么自动保证，未注明的由代码评审保证。

相关文档：[业务服务架构规范](service-architecture-standards.md) · [设计文档规范](design-document-standards.md) ·
[DDD 开发规范](../guides/ddd-development-guide.md) · [传统分层开发规范](../guides/layered-development-guide.md) ·
[跨服务与同服务模块协作](../guides/service-and-module-communication.md) · [生产检查清单](../checklists/web-service.md)

---

## 1. 工程与依赖

1. **必须** 以 `chaos-boot-parent` 为 parent，或在 `dependencyManagement` 中导入 `chaos-dependencies` BOM。守护：`chaos doctor`。
2. **必须** 不为 BOM 已管理的依赖（Spring Boot、Spring Cloud、chaos 各模块等）写 `<version>`。
3. **必须** 每个应用只选一个场景 starter：Servlet 业务服务用 `chaos-web-service-starter`，网关用 `chaos-gateway-starter`，
   授权服务器用 `chaos-authorization-starter`；其余能力按需追加能力 starter。Servlet 与 WebFlux 混用会被启动检查拦截。
4. **必须** 不直接依赖 `chaos-autoconfigure`，只通过 starter 引入。
5. **必须** `chaos-test-support` 只以 `test` scope 引入。
6. **必须** 不提交 `package-info.java` 与 `META-INF/spring.factories`；自动装配使用 `AutoConfiguration.imports`。守护：`chaos doctor`。
7. **应当** 新工程用 `chaos create project` 或 archetype 生成，不手工复制旧工程。

## 2. 架构风格选择

| 业务特征 | 风格 | 规范 |
| --- | --- | --- |
| 状态流转复杂、不变量多、需要跨服务事件协同 | DDD + 六边形 | [DDD 开发规范](../guides/ddd-development-guide.md) |
| 以增删改查为主、规则简单 | 传统分层 | [传统分层开发规范](../guides/layered-development-guide.md) |
| 早期简单、预期演进为复杂域 | 模块化单体（按业务包划分） | 同 DDD，业务包之间只经门面与事件协作 |

1. **必须** 在服务设计文档中写明所选风格及理由（见 [设计文档规范](design-document-standards.md)）。
2. **必须** 同一服务内只使用一种风格。
3. **应当** 只在读写模型差异明显时启用 CQRS（`CommandBus` / `QueryBus`），不要求所有服务使用。

## 3. 包结构与分层

包结构、分层依赖、读写分离、领域枚举、Spring 装配位置、同服务与跨服务协作的完整规则见
[业务服务架构规范](service-architecture-standards.md)（下称“架构规范”），本节只列要点：

1. **必须** 根包为 `com.<公司>.<服务>`，同一服务内按业务能力划分顶层业务包，每个业务包内部再分层。
2. **必须** DDD 业务包分为 `interfaces`、`application`、`domain`、`infrastructure` 四层；领域模型按聚合分子包
   `domain/model/<聚合名小写>/`，聚合写仓储与领域事件放在 `domain/repository`、`domain/event`；读侧查询走
   `application/port/*Queries`。传统分层业务包为 `controller`、`service`（`impl`）、`mapper`、`entity`、
   `model.{dto,vo,query,event}`、`listener`、`client`、`config`。目录树见架构规范第 2、9 节。
3. **必须** 领域层不 import Spring、MyBatis、Servlet、JPA 与本业务包其余各层；接口层与 PO 不依赖领域层，领域枚举不进入
   `*Response` / `*Result` 字段 / `*PO`。
4. **必须** Controller 不直接访问 Mapper，不接收或返回 PO / Entity。
5. **必须** 业务包之间只经对方的 `facade`（DDD）或 `service` 接口（分层）调用，不 import 对方的内部包；禁止循环依赖。
6. **必须** `@Configuration` 放在业务包的 `infrastructure/config`（分层：`config`），服务级装配才放服务根 `config`；
   多个业务包共用的代码放根包 `shared`，业务包不依赖根 `config`。
7. **必须** 编写架构测试（见第 13 节），让以上规则在构建时被检查。

## 4. 命名规范

按目录的完整后缀表见 [架构规范第 10 节](service-architecture-standards.md#10-命名后缀)。

| 类型 | 命名 | 示例 |
| --- | --- | --- |
| REST 控制器 | `*Controller` | `OrderController` |
| 应用服务（DDD） | `*ApplicationService` | `OrderApplicationService` |
| 业务服务（分层） | `*Service` / `*ServiceImpl` | `CustomerService` / `CustomerServiceImpl` |
| 聚合根 / 实体 | 业务名词，无技术后缀 | `Order`、`SkuInventory` |
| 聚合写仓储接口 / 实现 | `*Repository` / `*RepositoryImpl` | `OrderRepository` / `OrderRepositoryImpl` |
| 读端口 / 实现 | `*Queries` / `*QueriesImpl` | `OrderQueries` / `OrderQueriesImpl` |
| 其他出站端口 / 适配器（DDD） | 按职责命名，不加 `Port` 后缀 / `*Adapter` | `OrderPlacement` / `FeignOrderRemoteAdapter` |
| 同服务门面 / 实现（DDD） | `*Facade` / `*FacadeImpl`（在 `interfaces/facade`） | `InventoryFacade` / `InventoryFacadeImpl` |
| 持久化对象 | DDD：`*PO`；分层：`*Entity` | `OrderPO`、`CustomerEntity` |
| Mapper | `*Mapper` | `OrderMapper` |
| 命令 / 查询 / 结果（DDD 应用层） | `*Command` / `*Query`、`*PageQuery` / `*Result` | `CreateOrderCommand` |
| 接口入参 / 出参（DDD） | `*Request` / `*Response` | `CreateOrderRequest` |
| 入参 / 出参（分层、跨服务契约） | 全大写 `*DTO` / `*VO`，禁止 `*Dto` / `*Vo` | `CreateCustomerDTO`、`CustomerVO` |
| 领域事件 / 集成事件 | `*Event` / `*IntegrationEvent` | `OrderCreatedEvent` |
| 转换器 | `*Converter` | `OrderConverter` |
| 跨服务契约 | `*HttpApi`（`*-api` 中的 `@HttpExchange` 接口）、`*ApiClient`（可选 Feign 接口） | `OrderHttpApi` |
| 远程客户端（分层） | `*Client` / `*ClientImpl` | `OrderRemoteClient` |
| 配置属性 | `*Properties` | `OrderProperties` |
| 错误码枚举 | `{服务}ErrorCode` | `OrderErrorCode` |

方法命名：查询单个用 `get*`（不存在时抛异常）或 `find*`（返回 `Optional`），列表用 `list*`，分页用 `page*`；
写操作用业务动词（`create`、`pay`、`cancel`、`freeze`），不使用 `update*Status` 这类技术动词表达业务行为。

变量命名：

1. **必须** 字段与构造参数使用类型名首字母小写：`OrderService orderService`、`OrderMapper orderMapper`、
   `OrderApplicationService orderApplicationService`；同一类型有多个实例时在类型名前加限定词，如 `sourceOrder`、`targetOrder`。
2. **必须** 不使用自造缩写：禁止 `ordSvc`、`svc`、`mgr`、`repo`、`ctx`、`tmp`、`obj`、`str`、`res` 这类写法；
   业界通用缩写（`id`、`url`、`http`、`json`、`sql`、`dto`、`vo`）按单词处理，如 `orderId`、`callbackUrl`。
3. **应当** 局部变量用完整单词表达含义，如 `savedOrder`、`activeCustomer`；循环下标可以用 `i`、`j`。

## 5. 接口规范

1. **必须** 路径为 `/api/{资源}/{动作}`，资源用复数、短横线连接，例如 `/api/orders/create`、`/api/trade-orders/page`。
   路径中只有固定字面量，标准动作如下：

   | 操作 | 方法 | 路径 | 参数位置 |
   | --- | --- | --- | --- |
   | 分页 / 列表 | `GET`（参数不超过 3 个）或 `POST`（超过 3 个） | `/api/{资源}/page`、`/api/{资源}/list` | 查询参数 / 请求体 |
   | 详情 | `GET` | `/api/{资源}/detail` | 查询参数，如 `?id=1` |
   | 新增 | `POST` | `/api/{资源}/create` | 请求体 |
   | 修改 | `POST` | `/api/{资源}/update` | 请求体 |
   | 删除 | `POST` | `/api/{资源}/delete` | 请求体 |
   | 业务动作 | `POST` | `/api/{资源}/{业务动词}`，如 `/api/orders/pay` | 请求体 |

2. **必须** 禁止路径传参：不使用 `@PathVariable`，路径中不出现 `{id}` 这类占位符；参数放在查询参数（`GET`）或请求体（`POST`）中。
   原因：路径参数使网关路由、鉴权规则、限流与监控必须按通配符匹配，同一接口在访问日志和指标中被拆成无数条路径；
   业务 ID 出现在 URL 中，会被代理与访问日志完整记录。守护：`chaos doctor`。
3. **必须** 只使用 `GET` 与 `POST`：`GET` 只用于无副作用的查询，所有写操作使用 `POST`；不使用 `PUT`、`DELETE`、`PATCH`。守护：`chaos doctor`。
4. **必须** `GET` 请求的参数不超过 3 个（含分页参数），超过时改为 `POST`，参数封装为请求对象放在请求体中。守护：`chaos doctor`。
5. **必须** 返回业务对象本身，由 `chaos-web` 统一包装为 `Result`：

   ```json
   { "code": "0", "message": "success", "data": { }, "traceId": "4bf92f35...", "timestamp": 1733356800000 }
   ```

   `code` 为 `"0"` 表示成功；失败时为错误码（见第 6 节），HTTP 状态码同时表达错误类别。
6. **必须** 分页接口返回 `PageResult<T>`（`com.chaos.core.result`），每页条数加 `@Max(100)`。
7. **必须** 入参使用独立的 `*Request` / `*DTO` 并标注 Jakarta Validation 注解，Controller 标注 `@Validated`。
8. **必须** 写接口（新增、修改、状态变更）标注 `@Idempotent`，调用方携带 `Idempotency-Key` 请求头。
9. **必须** 非公开接口标注 `@RequireAccess(action = "{资源}:{动作}", resourceType = "{资源}")`，例如 `order:create`。
10. **必须** 手机号、身份证、邮箱、银行卡等字段在出参上标注 `@Sensitive`。
11. **可以** 按团队需要为对外接口标注 OpenAPI 注解（`@Tag`、`@Operation`、`@Schema`）补充中文说明，也可以直接依赖 Springdoc 从 Java 类型与 Jakarta Validation 注解自动推导契约；对易被刷的接口**应当**标注 `@RateLimit`。
12. **必须** 租户、用户身份从登录上下文（`LoginUserProvider`）获取，不从请求参数或请求头读取。

## 6. 错误码与异常

1. **必须** 业务错误码命名为 `{服务前缀}_{语义}`，全大写下划线，例如 `ORDER_NOT_FOUND`、`CRM_CUSTOMER_STATE_CONFLICT`。
   不使用纯数字或 `ORDER_404` 这类“前缀 + HTTP 数字”写法。
2. HTTP 状态由语义后缀决定（`ErrorCodeConventions`，Servlet 与 WebFlux 一致）：

   | 后缀 | HTTP | 后缀 | HTTP |
   | --- | --- | --- | --- |
   | `_NOT_FOUND` | 404 | `_RATE_LIMITED` | 429 |
   | `_UNAUTHORIZED`、`_INVALID_TOKEN` | 401 | `_INTERNAL_ERROR` | 500 |
   | `_FORBIDDEN` | 403 | `_UNAVAILABLE`、`_TIMEOUT` | 503 |
   | `_CONFLICT`、`_DUPLICATE`、`_CONCURRENT_MODIFICATION` | 409 | 其他 | 业务异常 400，其他异常 500 |

3. **必须** 业务规则拒绝抛 `BizException`；领域层（聚合、值对象）违反不变量时抛 `DomainException`，它同属业务拒绝；
   不可恢复的内部错误抛 `ChaosException` 或让异常自然传播。不得用 `RuntimeException` 或 `IllegalArgumentException` 携带业务含义
   （未分类的 `IllegalArgumentException` 被视为内部故障返回 500）。
   框架内置的业务拒绝还包括权限拒绝（`PermissionDeniedException`）与导入文件拒绝（`ImportRejectedException`，错误码 `IMPORT_*`）。
4. **必须** 能复用 `CommonErrorCode` 时直接复用，不重复定义“未登录”“无权限”等通用错误。
5. **必须** 错误码定义在服务的 `*-api` 模块（无 `-api` 模块时放在服务内 `error` 包），一旦发布只能新增，不得改名或改变含义。
6. **必须** 每个错误码的 JavaDoc 说明：产生原因、是否可重试、推荐处理方式、是否需要告警。
7. **应当** 错误提示提供多语言文案，消息 key 为 `chaos.error.{错误码}`。
8. **必须** 不把异常原文、SQL、堆栈或内部主机信息返回给调用方（5xx 响应由框架统一替换为通用提示）。

## 7. 跨服务调用

规则来源与反例见 [跨服务契约与事件的强制规则](../guides/service-and-module-communication.md)，完整规则见架构规范第 8 节。

1. **必须** 对外暴露调用的服务提供 `*-api` 模块，只包含：唯一的 HTTP 契约 `*HttpApi`（`@HttpExchange` 接口）、可选的 `@FeignClient` 接口
   `*ApiClient`、DTO / Request、错误码枚举、集成事件。不包含任何实现类，依赖只有 `chaos-core`（需要集成事件时加 `chaos-domain`）、
   校验注解与 `optional` 的 OpenFeign。
2. **必须** `*ApiClient` 与 `*HttpApi` 的方法、路径与参数一致，HTTP 方法均为抽象方法，不得写 `default` 方法（Feign 不会对其发起调用）。
3. **必须** 枚举语义字段以 `String` 传输，并在 DTO 中以 `STATUS_*` 常量发布全部合法取值；调用方引用常量，不手写字面量。
4. **必须** 调用方只依赖对方的 `*-api`，经本服务的端口接口（DDD：`application/port` 下按职责命名的端口，如 `OrderPlacement`；分层：`client/*Client`）隔离，
   具体实现放在适配器（DDD：`infrastructure/client/adapter`；分层：`client/impl`），只做调用与防腐转换，外部 DTO 不离开适配器；
   多个实现按配置属性 + `@ConditionalOnProperty` 选择，不使用 `@Primary`。业务规则写在本服务的应用层或服务层。
5. **必须** 远程调用放在本地数据库事务之外。
6. **应当** 为 `*-api` 编写契约测试：服务端响应能被契约解码、契约方法均为远程调用、状态常量与服务端枚举一致。

## 8. 同服务模块协作与事件

1. **必须** 同步协作只调用兄弟业务包的公开接口；异步协作发布进程内领域事件，由兄弟包监听。
2. **必须** 通过 `DomainEventPublisher` 发布领域事件：默认 `publish(...)` 在存在事务时于提交后派发，监听器看到的一定是已提交数据；
   对于状态历史、审计记录等要求与主聚合写入**同事务原子一致**的进程内监听器，使用 `publishInTransaction(...)`（或直接在用例事务内显式调用 `*Store`/`*Log` 端口）。
3. **必须** 需要写库的事件监听器声明 `@Transactional(propagation = Propagation.REQUIRES_NEW)`。
4. **必须** 订阅“可被补偿的动作”事件并累计状态的模块，同时订阅其补偿事件（例如预占与释放库存）。
5. **必须** 跨服务事件使用集成事件：定义在 `*-api`，通过 `IntegrationEventConverter` + `OutboxIntegrationEventRelay`
   在业务事务内写入 Outbox；不在事务内直接调用 MQ 发送。
6. **必须** 消费方以消息 ID 做幂等（`IdempotentMessageConsumer`），并用 `ContextRestoringMessageConsumer` 恢复 trace 与租户上下文。

## 9. 事务与一致性

1. **必须** 事务边界在应用层或服务层；短事务可统一使用 `@Transactional(rollbackFor = Exception.class)`，需要编程式切分长事务、将远程调用或文件 IO 剥离出数据库事务时使用 `TransactionExecutor`。
2. **必须** 需要并发防覆盖的表使用 `@Version` 乐观锁，更新冲突返回 `_CONFLICT` 类错误码。
3. **应当** 跨服务写操作首选 Outbox 最终一致；需要反向补偿的短流程使用 `SagaCoordinator` + `SagaDefinition`。
   涉及资金、库存等强补偿保证的场景**必须**开启 `chaos.process.saga.store=jdbc`（执行 `db/chaos-process-schema-{mysql,postgresql,h2}.sql` 中的 `chaos_saga_instance` 建表脚本），由持久化状态表与后台恢复任务保证进程崩溃后的自动接管补偿，并视业务等级配套离线对账。
4. **必须** 不把分布式锁作为并发问题的默认方案，优先使用乐观锁、唯一约束与幂等。

## 10. 多租户与数据权限

1. **必须** 租户 ID 来自登录用户或可信网关注入的上下文，不信任请求参数。
2. **必须** 租户缺失时拒绝请求，不得兜底为默认租户。
3. **必须** 共享库多租户的表包含租户列，由 MyBatis 租户插件自动追加条件；不手写租户条件。
4. **应当** 行级数据权限使用 `@DataScope` 与 `DataScopeProvider`，不在业务 SQL 中拼接权限条件。

详见 [多租户与数据权限指南](../guides/multi-tenant-guide.md)。

## 11. 日志

1. **必须** 使用 SLF4J，不使用 `System.out` / `printStackTrace`。
2. **必须** 不记录密码、token、密钥、完整证件号与银行卡号。
3. **必须** 记录异常时把异常对象作为最后一个参数传入：`log.error("支付回调处理失败, orderNo={}", orderNo, ex)`。
4. **应当** 业务拒绝（4xx）不打 ERROR；ERROR 只用于需要人工介入的问题。
5. 日志模板自动输出 MDC 字段 `traceId`、`spanId`、`tenantId`、`userId`、`appName`，业务代码不手工拼接这些字段。

详见 [日志约定](../capabilities/logging.md)。

## 12. 配置

1. **必须** 业务配置使用 `{应用前缀}.*`，不占用 `chaos.*`、`spring.*` 前缀；以 `@ConfigurationProperties` 绑定，不散落 `@Value`。
2. **必须** 配置属性字段写中文 JavaDoc：用途、单位、默认值、取值范围。
3. **必须** 密钥、口令只从环境变量或配置中心读取（`${ENV_NAME}`），不写入仓库。
4. **必须** 生产环境以 `prod` / `production` / `prd` profile 启动，使生产安全检查生效，并逐项核对 [生产检查清单](../checklists/web-service.md)。

## 13. 测试

1. **必须** 单元测试命名 `*Test`，放在 `src/test/java`；集成测试命名 `*IT`，放在 `src/integration-test/java`，Testcontainers 只在集成测试中使用。
2. **必须** 每个服务有架构测试：DDD 使用 `DddArchitectureAssertions.assertLayeredArchitecture(...)`
   （模块化单体追加 `assertModularBoundaries(...)`），分层使用 `LayeredArchitectureAssertions.assertFourTierStructure(...)`
   与 `assertSiblingModuleBoundaries(...)`。
3. **应当** 新服务同时启用按需规则（门面协作、外部契约防腐、远程实现按属性选择、严格包收口、端口实现与写模型边界、应用服务包私有边界），见 [架构规范第 11 节](service-architecture-standards.md#11-架构测试接入)。
4. **必须** 聚合根的状态流转、不变量与补偿逻辑有单元测试。
5. **应当** 复用 `chaos-test-support` 的 `@WithChaosContext`、`TestLoginUsers`、`ChaosMockMvcSecurity`，不在项目内复制测试工具类。
6. **应当** 修复缺陷时先写能复现缺陷的测试。

## 14. 注释

1. **必须** 注释以中文为主，技术名词保留英文。
2. **必须** 公共类、接口、枚举、配置类有类级 JavaDoc；公共方法写明用途、参数、返回值与异常。
3. **必须** 注释解释业务意图与设计原因，不逐行翻译代码；修改代码时同步修改注释，不保留失效注释。
4. `@author`：框架代码统一为 `Michael`；业务项目使用团队约定的作者名，生成代码时通过 `--author` 指定。
   `@since` 填写真实引入版本。

## 15. 代码生成

1. **应当** 实体、Mapper、CRUD 等样板代码用 `chaos generate` 生成，手工代码写在 `@chaos-preserve` 保护区内。
2. **必须** 提交 `.chaos-codegen/checksums.properties`：生成器据此识别手工修改，出现 `[CONFLICT]` 时先用 `--diff` 查看，不直接 `--overwrite force`。

## 16. 数据访问

1. **必须** SQL 只写在 Mapper XML 中：Mapper 接口上禁止 `@Select`、`@Insert`、`@Update`、`@Delete` 及 `@*Provider` 注解。
   XML 放在 `src/main/resources/mapper/{业务包}/{Mapper 名}.xml`，`namespace` 为 Mapper 接口全限定名（MyBatis-Plus 默认扫描 `classpath*:/mapper/**/*.xml`）。守护：`chaos doctor`。
   业务代码不使用 `JdbcTemplate` / `JdbcClient` 访问业务表：它们不经过 MyBatis 插件，会绕过租户隔离、数据权限与字段加密。
   确需使用时，在类上标注 `@SuppressWarnings("chaos-jdbc")` 并写明原因。守护：`chaos doctor`、opt-in `MapperSqlConventions.assertNoJdbcAccess`。
2. **必须** Java 代码中不拼接 SQL 片段：不使用 `QueryWrapper` 的 `last(...)`、`apply(...)`、`inSql(...)` 等接收 SQL 字符串的方法。守护：`chaos doctor`。
3. **可以** 单表按条件查询使用 `BaseMapper` 与 `LambdaQueryWrapper`（不含 SQL 字符串）；多表关联、聚合、批量更新一律写在 XML 中。
4. **必须** XML 中使用 `#{}` 绑定参数；确需 `${}`（如动态排序列）时，取值必须来自代码中的白名单常量。

## 17. 魔法值与过度封装

1. **必须** 不使用魔法值：有业务含义的数字与字符串（状态、类型、阈值、积分规则、渠道编码等）定义为枚举或命名常量，
   如 `TicketStatus.OPEN`、`WELCOME_POINTS_VIP`；`0`、`1`、空字符串等无业务含义的值除外。
2. **必须** 业务逻辑写在可直接阅读的代码中，不依赖隐式机制：不用反射读写私有字段、不用自定义注解加切面实现业务规则、
   不依赖方法名或字段名约定触发行为。框架提供的横切能力（鉴权、幂等、限流、事务、审计）按本规范的注解使用。
3. **必须** 不建立通用继承体系：不定义 `BaseService<T>`、`BaseController<T>` 这类泛型基类；业务类继承不超过一层（框架提供的 `BaseEntity`、`AggregateRoot` 等除外）。
4. **必须** 不重复封装框架与类库已有的能力：不再包一层 `RedisUtil`、`HttpUtil`、`JsonUtil`，直接使用框架组件或 Spring 提供的客户端。
5. **应当** 没有第二种实现或替换需求时，不额外引入工厂、策略、模板方法等抽象；架构规范要求的分层接口（门面、`service`、端口）除外。
6. **应当** 一个方法只做一件事，读者不跳转三层以上就能看懂主流程。

## 18. 提交前检查

- [ ] `mvn verify` 通过，包含架构测试。
- [ ] `chaos doctor --dir .` 无问题。
- [ ] 新增接口：路径、请求方式、参数位置、鉴权、幂等、校验、脱敏符合第 5 节。
- [ ] 新增 SQL：写在 Mapper XML 中，符合第 16 节。
- [ ] 无魔法值、自造缩写与多余封装（第 4、17 节）。
- [ ] 新增错误码：命名、HTTP 语义与 JavaDoc 符合第 6 节，并同步到设计文档。
- [ ] 新增跨服务调用或事件：符合第 7、8 节，`*-api` 契约测试通过。
- [ ] 设计文档已按 [设计文档规范](design-document-standards.md) 更新，且与代码一致。
