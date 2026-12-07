# 多租户隔离与数据权限实战指南

`chaos-framework` 原生支持 **单租户零侵入运行** 与 **SaaS 多租户全链路强隔离** 两种部署形态，覆盖从 API 网关、安全认证上下文、线程池/MQ 跨边界传播到 MyBatis SQL 改写、动态数据源路由与 Redis 缓存隔离的完整闭环。

---

## 1. 单租户模式 vs 多租户模式一键切换

框架场景模板在生产配置中默认关闭多租户（`chaos.tenant.enabled: false`），单租户企业内部系统开箱即用；SaaS 多租户系统按需开启：

```yaml
chaos:
  tenant:
    enabled: true
    fail-closed: true
    servlet-filter:
      enabled: true
      exclude-paths:
        - /actuator/**
        - /api/public/**
  mybatis:
    tenant:
      enabled: true
      column: tenant_id
      missing-tenant-behavior: DENY
      ignore-tables:
        - sys_dict
        - chaos_mq_outbox
```

---

## 2. 三种多租户数据隔离架构模式

```mermaid
flowchart LR
    Req["已认证请求 (JWT tenant_id)"] --> Filter["TenantAccessFilter<br/>校验租户 ACTIVE & 套餐未过期"]
    Filter --> Mode{"隔离级别"}
    Mode -->|共享库共享表| RowLevel["ChaosTenantLineHandler<br/>自动注入 WHERE tenant_id = '...'"]
    Mode -->|独立 Schema / 独立库| DsRoute["@DataSourceRoute + ChaosDynamicRoutingDataSource<br/>按租户或读写分离路由物理连接池"]
    Filter --> CacheKey["TenantKeyPrefixStrategy<br/>自动拼装 app:env:tenant:biz:key"]
```

### 2.1 行级隔离（共享库共享表 — 默认推荐）
- `ChaosTenantLineHandler` 基于 MyBatis-Plus `TenantLineInnerInterceptor` 自动在 `SELECT / INSERT / UPDATE / DELETE` 中追加 `tenant_id` 条件。
- **双重防 SQL 注入**：先经过 `chaos.mybatis.tenant.id-pattern` 正则白名单校验，再经 `SqlLiterals` 按数据库方言（MySQL / PostgreSQL）安全转义。
- **Fail-Closed 默认拒绝**：当 `missing-tenant-behavior: DENY`（默认）且当前线程缺失租户上下文时，直接抛出 `ChaosDiagnosticException` 阻断全表读写。

### 2.2 动态多数据源与独立库隔离（`@DataSourceRoute`）
当大客户需要独立物理数据库或读写分离时，配置 `ChaosDynamicRoutingDataSource` 并使用 `@DataSourceRoute` 注解切换数据源：

```java
@DataSourceRoute("analytics-replica")
public List<OrderReportVO> queryMonthlyReport(String month) {
    return reportMapper.selectMonthly(month);
}
```

> [!WARNING]
> Spring 事务在开启瞬间即绑定物理 JDBC 连接。`DataSourceRouteAdvisor` 已默认设置最高切面优先级（先于 `@Transactional` 执行）；请勿在已开启外层 `@Transactional` 的同一线程内嵌套切换不同数据源。

---

## 3. 租户身份安全边界（防越权铁律）

1. **禁止信任客户端自带 `X-Tenant-Id` 请求头**：
   - `chaos-gateway` 默认将 `X-User-Id`、`X-Tenant-Id` 列入 `internal-headers`，入站时无条件剥离客户端伪造头，仅在验签通过后由网关回填真实 JWT Claim 中的租户标识。
   - 下游微服务创建业务数据时，必须从已认证的 `LoginUser.tenantId()` 取值。
2. **套餐特性门禁（`@RequireTenantAccess`）**：
   - 在 Controller 方法上标注 `@RequireTenantAccess(feature = "advanced-export")`，由 `TenantPolicyAccessInterceptor` 自动校验租户状态、套餐有效性与功能授权。

---

## 4. 行级数据权限（`@DataScope`）

除租户隔离外，同一租户内部支持部门级、个人级精细化行权限过滤：

1. 实现 `DataScopeProvider` Bean，根据当前 `LoginUser` 返回增量规则（如 `DataScopeCondition.eq("buyer_id", user.userId())` 或 `DataScopeCondition.in("dept_id", user.deptIds())`）；
2. 在应用服务查询方法上标注 `@DataScope("order")`；
3. `ChaosDataPermissionHandler` 自动生成增量 AST 条件并与原 SQL `WHERE` 安全合并（无占位符翻倍隐患）。
