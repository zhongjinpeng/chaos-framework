# 传统分层 CRUD 开发规范

`chaos-framework` 坚持**务实工程化原则**，绝不强制所有简单业务套用全套 DDD 聚合与仓储转换。对于字典配置、后台管理、主数据维护与数据报表服务，推荐采用轻量级 **传统四层 CRUD 架构**（可通过 `chaos create project <name> --template layered` 或 `chaos generate crud --style layered` 一键生成）。

---

## 1. 适用场景判定矩阵

| 业务特征 | 推荐架构风格 | CLI 脚手架 / 生成命令 |
| --- | --- | --- |
| 字段增删改查为主、状态流转简单、单表或少量关联查询 | **传统分层（Layered CRUD）** | `chaos create project <name> --template layered` + `chaos generate crud --style layered` |
| 状态机复杂、多角色权限/金额风控不变量密集、需跨服务可靠事件协同 | **领域驱动（DDD + Hexagonal）** | `chaos create project <name> --template ddd` + `chaos generate crud --style ddd` |
| 前期业务简单但预期未来演进为复杂域 | **模块化单体（Modular Monolith）** | `chaos create project <name> --template monolith` |

---

## 2. 标准目录结构

```text
com.acme.catalog
├── controller                        Web 接口层（@RestController + @Validated + @RequireAccess）
│   └── ProductController.java
├── service                           业务逻辑层（接口 + 实现）
│   ├── ProductService.java
│   └── impl/ProductServiceImpl.java
├── mapper                            数据持久层（MyBatis-Plus BaseMapper）
│   └── ProductMapper.java
├── entity                            数据库实体（继承 BaseEntity，自动具备审计填充与逻辑删除；租户列由各实体声明，SQL 条件由多租户插件追加）
│   └── ProductEntity.java
├── model
│   ├── dto/                          入参 DTO（CreateProductDTO 等，严禁直接用 Entity 接收前端入参）
│   ├── vo/                           出参视图 VO（ProductVO 等，支持 @Sensitive 自动脱敏）
│   ├── query/                        分页 / 查询条件（ProductPageQuery）
│   └── event/                        进程内事件（*Event）
├── listener/                         事件监听器（*Listener）
├── client/                           跨服务调用接口 *Client；client/dto 本地 DTO，client/impl 实现（外部 *-api 类型不出此包）
└── config/                           本业务包的 Spring @Configuration
```

完整规则、命名后缀与守护断言见 [业务服务架构规范第 9 节](../standards/service-architecture-standards.md#9-layered-包结构)。

---

## 3. 关键编码红线（即使是简单 CRUD 也必须遵守）

1. **禁止 Controller 直接返回或接收 `Entity`**：
   - 前端入参必须使用独立 `Request/DTO` 并标注 `@NotBlank` / `@NotNull` / `@Size` 等校验注解，防止批量赋值（Mass Assignment）篡改 `tenantId`、`deleted`、`version` 等受保护列。
   - 接口响应统一直接返回 `VO` 或 `PageResult<VO>`（由 `chaos-web` 自动包装为标准 `Result<T>`），敏感字段（手机号、身份证、邮箱）标注 `@Sensitive(SensitiveStrategy.MOBILE)` 自动脱敏。
   - 入参与出参类名统一使用全大写后缀 **`*DTO`** 与 **`*VO`**（杜绝 `*Dto` / `*Vo` 混写），并配合 `LayeredArchitectureAssertions` 自动守卫四层职责与同服务跨子模块调用边界（完整可运行样板见 `chaos-examples/example-crm` 与 [跨服务与同服务跨模块调用指南](service-and-module-communication.md)）。
2. **继承 `BaseEntity` 获得统一治理能力**：
   - 自动填充 `createdBy` / `createdAt` / `updatedBy` / `updatedAt`（基于框架可测 `Clock`）。
   - 需要并发防覆盖的表增加 `@Version private Long version;`，`ChaosMetaObjectHandler` 会在插入时自动初始化为 `0`。
3. **写操作幂等与接口鉴权**：
   - 新增/修改/状态变更接口统一添加 `@Idempotent` 与 `@RequireAccess(action = "product:write", resourceType = "product")`。
4. **分页查询防护与跨服务可靠事件**：
   - 分页入参限制 `@Max(100)`，底层由 `chaos.mybatis.pagination.max-limit=500` 双重兜底防止全表拉取 OOM（分页契约 `PageQuery`/`PageResult` 位于 `chaos-core`，无需引入 `chaos-domain`）。
   - 分层服务需要对外发布跨服务可靠事件时，直接注入 `IntegrationEventPublisher`（`chaos-service`）在 `@Transactional` 本地事务内将 `IntegrationEvent` 写入 Outbox，无需为了发消息强造 DDD 聚合根。

---

## 4. 向 DDD 架构平滑演进路径

当某个传统 CRUD 模块业务复杂度显著上升时，无需推翻重写：
1. 将原 `ProductEntity` 下沉重命名为 `infrastructure.persistence.po.ProductPO`；
2. 提炼纯 Java 聚合根 `domain.Product` 收拢分散在 `ServiceImpl` 中的 `if/else` 状态校验；
3. 原 `ProductController` 外部 HTTP 路由、入参 `Request` 与出参 `VO` 协议保持 **100% 兼容不变**；
4. 引入 `DddArchitectureAssertions` 固化新的包边界。
