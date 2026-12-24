# 多租户隔离与数据权限实战指南

`chaos-framework` 原生支持 **单租户零侵入运行** 与 **SaaS 多租户全链路强隔离（共享表行隔离 / 独立 Schema / 独立物理库混合并存）**，覆盖从 API 网关、Servlet/WebFlux 服务入口、线程池/MQ/定时任务跨边界传播到 MyBatis SQL 改写、动态数据源路由、两级缓存隔离与套餐特性门禁的完整闭环。

---

## 1. 单租户模式 vs 多租户模式配置

SaaS 多租户系统核心配置示例：

```yaml
chaos:
  tenant:
    enabled: true
    fail-closed: true
    filter:
      enabled: true
      exclude-paths:
        - /actuator/**
        - /error
    # WebFlux 响应式服务使用 reactive-filter:
    # reactive-filter:
    #   enabled: true
  mybatis:
    tenant:
      enabled: true
      column: tenant_id
      missing-tenant-behavior: deny
      ignore-table-prefixes: []      # 4.4.0 起默认为空，sys_ 表同样按租户隔离
      ignore-tables:
        - chaos_mq_outbox
  redis:
    key-prefix: ${spring.application.name}
    tenant-isolation-enabled: true
    global-cache-names:
      - public-dicts
```

---

## 2. 三种多租户数据隔离架构模式

```mermaid
flowchart LR
    Req["已认证请求 (JWT tenantId)"] --> Filter["TenantAccessServletFilter / ReactiveTenantAccessWebFilter<br/>校验租户 ACTIVE & 套餐未过期"]
    Filter --> Mode{"TenantIsolationMode"}
    Mode -->|SHARED_SCHEMA 共享表| RowLevel["ChaosTenantLineHandler<br/>自动注入 WHERE tenant_id = '...'"]
    Mode -->|SCHEMA / DATABASE 物理隔离| DsRoute["ChaosDynamicRoutingDataSource + TenantDataSourceProvider<br/>切换物理连接池或连接级 Schema（自动跳过行级改写）"]
    Filter --> CacheKey["TenantAwareCacheKeyStrategy<br/>自动拼装 prefix:t:tenantId:cache:key"]
```

### 2.1 共享库共享表行级隔离（`SHARED_SCHEMA` — 默认）
- `ChaosTenantLineHandler` 基于 MyBatis-Plus `TenantLineInnerInterceptor` 自动在 `SELECT / INSERT / UPDATE / DELETE` 中追加 `tenant_id` 条件。
- **双重防 SQL 注入**：先经过 `chaos.mybatis.tenant.id-pattern`（`[A-Za-z0-9_.:@-]{1,128}`）正则白名单校验，再经 `SqlLiterals` 按数据库方言（MySQL / PostgreSQL）安全转义。
- **Fail-Closed 默认拒绝**：当 `missing-tenant-behavior: deny`（默认）且当前线程缺失租户上下文时，直接抛出 `ChaosDiagnosticException` 阻断全表读写；定时任务与 MQ 消费分别通过 `DistributedJobRunner#runForTenant` 和 `ContextRestoringMessageConsumer` 绑定租户上下文。

### 2.2 租户级 `DATABASE` / `SCHEMA` 物理隔离动态路由（`ChaosDynamicRoutingDataSource`）
当 SaaS 平台中部分大客户租户需要独立 Schema（`TenantIsolationMode.SCHEMA`）或独立数据库实例（`TenantIsolationMode.DATABASE`）时，开启 `chaos.mybatis.tenant.routing-enabled=true`：

```yaml
chaos:
  mybatis:
    tenant:
      enabled: true
      routing-enabled: true
      schema-prefix: "tenant_"
      default-schema: "public"
```

并注册 `TenantDataSourceProvider` Bean 为 `DATABASE` 隔离级别租户提供物理 `DataSource`：

```java
@Bean
TenantDataSourceProvider tenantDataSourceProvider(TenantDataSourceRegistry registry) {
    return tenantId -> registry.findDedicatedDataSource(tenantId);
}
```

运行机制：
- **三种隔离模式混合并存**：`ChaosDynamicRoutingDataSource` 根据 `TenantStatusProvider` 返回的 `TenantDescriptor.isolationMode()` 动态决策——`DATABASE` 租户路由至专属物理连接池；`SCHEMA` 租户复用主连接池并在借出连接时切换至 `<schema-prefix><tenantId>`、归还连接池前自动恢复 `default-schema`；`SHARED_SCHEMA` 租户继续走主库。
- **自动联动跳过行级改写**：开启 `routing-enabled=true`、当前租户处于 `DATABASE` 或 `SCHEMA` 模式且确实解析出路由键、并且没有显式切到其他数据源时，`ChaosTenantLineHandler` 才跳过 `WHERE tenant_id = ...` 注入，此时物理隔离表无需冗余 `tenant_id` 列。未开启路由时，即使租户隔离模式为 `DATABASE` / `SCHEMA` 也照常追加租户条件（连接落在共享主库）。
- **按注解切换分析/归档库**：业务内的非租户逻辑库（如报表库）仍可通过 `@DataSourceRoute("analytics")` 显式切换。显式路由期间框架会照常追加 `tenant_id` 条件，这些库的表需要有租户列，或把表加入 `chaos.mybatis.tenant.ignore-tables`。
- **租户列写入校验**：`TenantColumnGuardInnerInterceptor` 拒绝把 `tenant_id` 写成其他租户的 INSERT / UPDATE（含 `setSql` 写法），跨租户写入用 `@InterceptorIgnore(tenantLine = "true")` 放行，见 [chaos-mybatis](../modules/chaos-mybatis.md#租户列写入校验tenantcolumnguardinnerinterceptor)。

> [!WARNING]
> **与全局读写分离互斥**：`chaos.mybatis.tenant.routing-enabled=true` 与全局 `chaos.mybatis.read-write.enabled=true` **不可同时开启**（启动期直接报错拦截），避免全局只读副本代理覆盖租户独立物理库路由。同时，Spring 事务在开启瞬间即绑定物理 JDBC 连接，请勿在已开启外层 `@Transactional` 的同一线程内中途切换 `TenantContext`。

### 2.3 Redis 缓存与两级缓存租户隔离
`chaos.redis.tenant-isolation-enabled` 默认开启，自动装配 `TenantAwareCacheKeyStrategy` 并同时作用于 `TwoLevelCacheManager`（Caffeine L1 + Redis L2）与 Spring `RedisCacheManager`：不同租户读写同名缓存键自动隔离，公共字典等跨租户共享缓存通过 `chaos.redis.global-cache-names` 声明白名单。

---

## 3. 租户身份安全边界与套餐特性门禁

1. **严禁信任客户端伪造的 `X-Tenant-Id` 请求头**：
   - `chaos-gateway` 默认将 `X-User-Id`、`X-Tenant-Id`、`X-Gray-Tag` 列入 `internal-headers`，入站无条件剥离。
   - **无租户令牌防越权**：已认证但 token 不含租户 claim 的请求（如平台账号、`client_credentials`）携带 `X-Tenant-Id` 请求头时，网关默认直接返回 **403**（仅在确认下游已校验平台管理员跨租户权限时，才显式开启 `chaos.gateway.tenant.allow-authenticated-tenant-selection=true`）。
   - 下游微服务业务代码统一从可信 `LoginUserUtils.tenantId()` / `TenantContext` 获取租户。
2. **套餐特性与配额门禁（`@RequireTenantAccess`）**：
   - 在 Controller 类或方法上标注 `@RequireTenantAccess(feature = "ai_assistant")`（或自定义策略名 `@RequireTenantAccess("ENTERPRISE_ONLY")`），由 `TenantPolicyAccessInterceptor` 自动核验当前租户 `TenantDescriptor.plan().quotas()` 中对应功能配额或委托 `TenantAccessAuthorizer` 判定。

---

## 4. 行级数据权限（`@DataScope` 与 `StandardDataScopeProvider`）

除租户隔离外，同一租户内部支持“全量 / 部门集合 / 本部门 / 仅本人”精细化行权限过滤：

### 方式一：零代码启用内置 `StandardDataScopeProvider`（推荐）

```yaml
chaos:
  mybatis:
    data-scope:
      enabled: true
      empty-condition-behavior: deny
      standard-provider:
        enabled: true
        dept-column: dept_id
        self-column: created_by
        all-scope-roles: [admin]
        role-scopes:
          dept_manager: DEPT_IN
          team_lead: DEPT
          staff: SELF
        scopes:
          order:
            table-alias: o
            dept-column: sales_dept_id
            self-column: buyer_id
```

在查询方法上标注 `@DataScope("order")`（或无参 `@DataScope` 使用默认列名），`StandardDataScopeProvider` 自动从 `AccessSubject` 读取角色与 `deptId` / `deptIds` 属性（多角色命中时取最宽权限 `ALL > DEPT_IN > DEPT > SELF`；同时兼容 PostgreSQL 数值型列字面量）。

### 方式二：自定义 `DataScopeProvider` Bean

复杂业务规则可直接实现 `DataScopeProvider#condition(DataScopeRequest)`，结合 `DataScopeAuthorizationService` 复用 RBAC/ABAC 引擎决策后返回 `DataScopeCondition`，由 `ChaosDataPermissionHandler` 安全合并至 SQL AST（空条件在默认 `empty-condition-behavior=deny` 下注入 `1 = 0` fail-closed 拒绝）。
