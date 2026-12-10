# 跨服务远程调用与同服务多业务模块协作开发指南（DDD 与 LAYERED 双范式对照）

在企业级微服务开发中，无论团队采用 **DDD 领域驱动架构** 还是 **LAYERED 传统四层架构**，最核心的两条工程边界是：
1. **微服务与微服务之间怎么调（跨服务调用）**：对外契约放在哪里最内聚？消费方怎么隔离外部 DTO、透传链路与凭证、避免慢 RPC 拖垮数据库连接池？
2. **同一个服务内部，不同业务模块之间怎么调（服务内互调）**：怎样既保持工程轻量（避免一个服务拆出五六个零碎 Maven 子模块），又严格锁住包边界、防止跨模块乱调 `Mapper`/`Entity` 形成大泥球？

强制规则（包结构、门面边界、`*-api` 契约、端口/适配器与防腐层、按属性选择实现）以 [业务服务架构规范](../standards/service-architecture-standards.md) 第 7、8 节为准，本指南结合样板讲解用法。

本指南直接对照仓库内三套标准样板展开：
- **DDD 对外契约服务**：`chaos-examples/example-order`（`order-api` + `order-server`）
- **DDD 同服务多业务模块 + 跨服务调用**：`chaos-examples/example-mall`（`mall-server` 内按 `inventory` / `promotion` / `checkout` 顶层包隔离 + 调 `order-api`）
- **LAYERED 同服务多业务模块 + 跨服务调用**：`chaos-examples/example-crm`（`crm-api` + `crm-server` 内按 `customer` / `points` / `ticket` 顶层包隔离 + 调 `order-api`）

---

## 一、标准工程结构：每个微服务最多 `*-api` + `*-server` 两个 Maven 模块

- **子模块命名**：统一使用 `<业务域>-api` 与 `<业务域>-server`（如 `order-api` / `order-server`、`crm-api` / `crm-server`），不重复外层目录前缀；无需对外暴露 RPC 契约的服务只需一个 `mall-server`。
- **服务内部多业务模块划分**：常规微服务**无需**为内部业务域拆多个 Maven 子模块，直接在 `*-server` 下按顶层业务包（如 `mall.{inventory, promotion, checkout}`、`crm.{customer, points, ticket}`）隔离，配合 `DddArchitectureAssertions` / `LayeredArchitectureAssertions` 在单测阶段强制拦截越界 `import` 与反向循环依赖即可（仅超大型多团队合并部署单体才考虑拆 Maven 子模块）。

```text
chaos-examples/
├── example-gateway/                    # 1. API 流量网关
├── example-auth-server/                # 2. OAuth2 统一认证授权中心
│
├── example-order/                      # 3. 【DDD 对外契约微服务】
│   ├── order-api/                      #    ├─ 公开二方契约：api.{client, dto, request, error, event}（OrderHttpApi + 可选 OrderApiClient + OrderDTO）
│   └── order-server/                   #    └─ 订单 DDD 实现：interfaces.rest / application / domain / infrastructure
│
├── example-mall/                       # 4. 【DDD 同服务多业务包 + 跨服务调用样板】
│   └── mall-server/                    #    └─ 单运行模块内按顶层业务包隔离：
│       └── .../examples/mall/
│           ├── inventory/              #       ├─ 库存模块：facade.{command, dto, event} / application.service / domain.model.skuinventory
│           ├── promotion/              #       ├─ 营销模块：facade.dto / application.service（监听 StockReservedEvent）
│           └── checkout/               #       └─ 结算模块：同服务调库存/营销 Facade + 跨服务调 order-api + Saga 补偿
│
└── example-crm/                        # 5. 【LAYERED 传统四层同服务多业务包 + 跨服务调用样板】
    ├── crm-api/                        #    ├─ 公开二方契约：api.{client, dto, request, error}（CustomerApiClient + CustomerProfileDTO）
    └── crm-server/                     #    └─ 单运行模块内按顶层业务包隔离：
        └── .../examples/crm/
            ├── customer/               #       ├─ 客户模块：controller / service(.impl) / mapper / entity / model.{dto, vo, event}
            ├── points/                 #       ├─ 积分模块：controller / service(.impl) / listener / mapper / entity / model.{dto, vo}
            └── ticket/                 #       └─ 工单模块：controller / service(.impl) / client.{dto, impl} / config / mapper / entity / model.{dto, vo}
```

---

## 二、DDD 与 LAYERED 协作范式全景对照表

| 架构维度 | DDD 领域驱动架构（`example-mall` + `example-order`） | LAYERED 传统四层架构（`example-crm`） |
| --- | --- | --- |
| **单模块内部包分层** | `interfaces.{rest,messaging}` → `application.{service,command,query,result,port}` → `domain.{model.<聚合>,repository,event}` ← `infrastructure.{config,persistence,client.adapter,messaging}` | `controller` → `service` + `service.impl` → `mapper` → `entity`，配合 `model.{dto,vo,query,event}`、`listener`、`client.{dto,impl}`、`config` |
| **同服务跨业务包同步调用** | 调用兄弟业务包的 **`facade` 公开门面接口**（`InventoryFacade`、`PromotionFacade`），入参/出参使用 `facade.command` / `facade.dto` | 调用兄弟业务包的 **`service` 公开业务接口**（`CustomerService`、`PointsService`），入参/出参使用全大写 `*DTO` / `*VO` |
| **同服务跨业务包禁令** | 严禁跨包 `import` 兄弟的 `domain`、`application`、`infrastructure`，且严禁反向循环依赖 | 严禁跨包 `import` 兄弟的 `service.impl`、`mapper`、`entity`、`controller`，且严禁反向循环依赖 |
| **同服务事件解耦** | 发布 `facade.event.*Event`（`DomainEvent`），兄弟包 `@EventListener` 订阅 | 发布 `model.event.*Event`（`DomainEvent`），兄弟包独立 `listener/*Listener` 订阅 |
| **跨微服务远程调用** | 仅引入外部 `order-api`；`application.port.OrderRemotePort` 防腐端口 + `infrastructure.client.adapter.{FeignOrderRemoteAdapter, RestClientOrderRemoteAdapter}`（OpenFeign 或 `ServiceRestClients`） | 仅引入外部 `order-api`；`client.OrderRemoteClient` 接口 + `client.impl.{FeignOrderRemoteClientImpl, RestOrderRemoteClientImpl}`（OpenFeign 或 `ServiceRestClients`） |
| **跨服务可靠集成事件** | `OutboxIntegrationEventRelay` + `IntegrationEventConverter`（支持同一领域事件 1 对多扇出写入 Outbox） | 直接注入 `IntegrationEventPublisher` 在本地事务内将 `IntegrationEvent` 写入 Outbox |
| **事务与远程调用一致性** | 跨服务写操作无法共享本地事务：使用 `SagaCoordinator` 编排本地预占与远程下单，失败自动逆向释放库存 | **远程读/核验严禁放进 `@Transactional`**：先在本地事务外调 `orderRemoteClient.getVerifiedOrder`，再在 `TransactionTemplate` 内原子执行多业务包写库 |
| **实现选择** | `example.order-client.type` + `@ConditionalOnProperty` 选择 Feign / HttpExchange 适配器，不用 `@Primary` | 同左，`client.impl` 两个实现按属性装配 |
| **自动化架构测试守卫** | `DddArchitectureAssertions`（默认 + `assertCrossModuleAccessOnlyViaFacade` / `assertExternalApiConfinedToAdapters` / `assertRemoteAdaptersSelectedByProperty`）+ `MallCheckoutArchitectureTest` | `LayeredArchitectureAssertions`（默认 + `assertExternalApiConfinedToClientImplementations` / `assertRemoteClientsSelectedByProperty`）+ `LayeredCrmArchitectureTest` |

---

## 三、DDD 落地要点（`mall-server`）

1. **门面接口同步协作 + 领域事件解耦**：
   - `mall.inventory` 只通过 `facade` 包对外暴露 `InventoryFacade`、`ReserveStockCommand`、`StockReservationDTO`、`StockReservedEvent`；内部聚合根 `SkuInventory` 封装在 `domain.model.skuinventory`；
   - `mall.promotion` 单向监听 `StockReservedEvent` 更新商品热销计数，`inventory` 对 `promotion` 零感知；
   - 预占可能被 Saga 补偿释放，因此 `inventory` 在 `release` 时对称发布 `StockReleasedEvent`，`promotion` 订阅后回退计数。
     **凡是订阅“可被补偿的动作”事件并累计状态的模块，必须同时订阅其补偿事件**。
2. **跨服务防腐端口 + Saga 补偿**：
   - `mall-server` 在 `pom.xml` 中只依赖 `com.chaos:order-api`，绝不引入 `order-server`；
   - `CheckoutApplicationService` 通过 `SagaCoordinator` 将本地 `inventoryFacade.reserve`（补偿动作 `inventoryFacade.release`）与远程 `orderRemotePort.createRemoteOrder` 串联，远程熔断或报错时自动释放预占库存。

---

## 四、LAYERED 传统四层落地要点（`crm-server`）

1. **职责分包与全大写 `*DTO` / `*VO`**：
   - 每个业务包严格划分为 `controller`、`service`、`service.impl`、`mapper`、`entity`、`model.{dto,vo,event}`（外加按需的 `listener` 与 `client`）；
   - `Controller` 严禁直连 `Mapper` 或返回 `Entity`；`CustomerVO` 通过 `@Sensitive(SensitiveStrategy.MOBILE)` 自动对手机号脱敏。
2. **远程 HTTP 置于事务外，同服务多模块置于同一事务内**：
   - `AfterSaleTicketServiceImpl#createTicket` 先在本地事务**外**调用 `orderRemoteClient.getVerifiedOrder(dto.orderNo())` 核验远程订单，不占用 JDBC 连接；
   - 随后在 `transactionTemplate.execute(...)` 本地事务**内**依次调用 `customerService.getRequiredActiveCustomer(...)`、插入工单表、调用 `pointsService.grantPoints(...)`（`Propagation.REQUIRED` 共享同一本地事务，积分异常时工单插入自动原子回滚）。
3. **`AFTER_COMMIT` 写库监听器独立事务**：
   - `CustomerRegistrationPointsListener` 在主事务提交后触发，显式声明 `@Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)` 开启新事务发放欢迎积分。

---

## 五、跨服务契约与事件的强制规则

以下规则均来自示例中真实出现过的缺陷，对应的自动化守卫已加入测试。

| 规则 | 反例（已修复） | 守卫 |
| --- | --- | --- |
| `*-api` 以 `@HttpExchange` 接口 `*HttpApi` 为唯一 HTTP 契约；可选的 `@FeignClient` 接口必须与之一致且方法全部是抽象方法 | `OrderApiClient.getByOrderNo` 写成抛异常的 `default` 方法：Feign 直接执行方法体、不发请求，CRM 建售后工单必然失败；测试桩覆盖了该方法而掩盖问题 | `OrderApiContractTest#feignContractMethodsShouldAllBeRemoteCalls` |
| 契约中的枚举语义字段用 `String` 传输，但必须在 `*-api` 发布合法取值常量，消费方禁止手写字面量 | CRM 判断 `"CANCELLED"`，订单服务实际返回 `CANCELED`，“已取消订单不可建售后”规则永远不触发 | `OrderDTO.STATUS_*` + `OrderApiContractTest#publishedStatusConstantsShouldMatchServerOrderStatus` |
| 远程客户端适配器只做调用与防腐转换，业务规则放在服务层；外部 `*-api` 类型不离开适配器 | 取消校验在 Feign / RestClient 两个适配器里各写一份 | 代码评审 + `assertExternalApiConfinedToAdapters` / `assertExternalApiConfinedToClientImplementations` |
| 对外集成事件放在 `*-api`（Published Language），领域事件不含 Topic 等消息概念；应用服务通过 `OutboxIntegrationEventRelay` + `IntegrationEventConverter` 发布 | 应用服务手工拼装 Map 写 outbox，领域事件携带 `TOPIC` | `OrderOutboxWiringTest`（启动完整上下文验证事件写入 outbox 表） |
| 仓储 / 查询端口不得提供返回空结果的 `default` 实现 | `OrderRepository.findById` 默认返回 `Optional.empty()`，漏实现时静默表现为“订单不存在” | 编译期强制实现 |
| 多租户写入不得兜底默认租户 | 积分发放在租户为空时写入 `"default"` 租户 | `PointsServiceImpl` 直接拒绝 |

注册了 `IntegrationEventConverter` 却没有 Outbox 输出端口（未引入 `chaos-mq-starter`）时，`OutboxIntegrationEventRelay` 会在启动时抛出
`ChaosDiagnosticException`，不再静默丢弃集成事件。

---

## 六、运行验证命令

```bash
# 1. 验证公开 API 契约与全仓模块/包依赖架构门禁
./mvnw -B -pl chaos-examples/example-order/order-api,chaos-examples/example-crm/crm-api,chaos-architecture-tests -am test

# 2. 在线环境一键运行商城（DDD）与 CRM（LAYERED）完整单测
./mvnw -B -pl chaos-examples/example-mall/mall-server,chaos-examples/example-crm/crm-server -am test
```
