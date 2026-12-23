# chaos-tenant

## 职责

提供 SaaS 租户生命周期、状态、套餐和隔离模式核心契约。源码目录为 `chaos-tenant`，对外 artifactId 为 `chaos-tenant`。

该模块不依赖 Spring、数据库、Redis、MQ 或对象存储 SDK，只定义 framework 级租户治理端口。

## 依赖方式

业务应用通过 `chaos-tenant-starter`、`chaos-web-service-starter`、`chaos-cloud-reactive-starter` 或 `chaos-gateway-starter` 自动引入；纯契约模块可直接依赖 `com.chaos:chaos-tenant`（`servlet` 与 `reactive` 适配器包均为 optional 依赖）。

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-tenant-starter</artifactId>
</dependency>
```

## 配置

```yaml
chaos:
  tenant:
    enabled: true
    fail-closed: true        # 推荐的生产默认值：租户状态未知时拒绝，避免租户中心异常导致越权
    filter:
      enabled: false         # Servlet 服务端租户状态校验，默认关闭
      exclude-paths:
        - /actuator/**
        - /error
```

### Servlet 与 WebFlux 响应式租户门禁

只在网关校验时，绕过网关内网直连的服务不受约束，因此框架同时提供两套入口门禁：

- **Servlet 栈（`TenantAccessServletFilter`，`com.chaos.tenant.servlet`）**：顺序 `-90`（位于 Spring Security `-100` 之后），读取已认证的 `RequestContext` 租户 ID，排除路径按应用内规范化路径匹配并直接拒绝含 `..` / `;` 等歧义路径；
- **WebFlux 响应式栈（`ReactiveTenantAccessWebFilter`，`com.chaos.tenant.reactive`）**：由 `chaos.tenant.filter.enabled=true` 开启，在 `ReactiveBearerAuthenticationWebFilter` 之后从 Reactor `Context` 读取租户 ID 并校验状态；
- 两者均**绝不直接读取不可信客户端请求头**，校验拒绝时返回统一 `403 ApiResult` JSON 并计入 `chaos.tenant.denied` 指标。

### 接口租户访问策略与套餐特性门禁（`@RequireTenantAccess`）

`TenantAccessServletFilter` 校验租户是否处于 `ACTIVE` 状态；接口允许哪类租户或哪种付费套餐调用则通过 `@RequireTenantAccess` 声明：

```java
// 1. 按应用自定义租户策略名校验
@RequireTenantAccess(TenantAccessPolicies.ORGANIZATION)
@RestController
class OrderController {

    // 2. 按租户套餐特性 / 配额键（TenantPlan.quotas()）校验：要求目标特性配额 > 0（或由 TenantAccessAuthorizer 授权 "feature:ai_assistant"）
    @PostMapping("/ai-summary")
    @RequireTenantAccess(feature = "ai_assistant")
    public SummaryVO generateSummary(@RequestBody SummaryRequest request) { ... }
}
```

策略名及含义由应用定义。应用实现 `TenantAccessAuthorizer` 判断当前 `tenantId` 是否满足策略，并通过 `TenantAccessDeniedHandler` 选择稳定的业务异常；配置了 `feature` 属性时，自动校验当前租户 `TenantDescriptor.plan().quotas()` 中对应特性配额是否大于 0。框架负责方法级覆盖类级、OPTIONS/非 Controller 放行及从可信 `RequestContext` 获取租户。

未注册 `TenantAccessAuthorizer` 时使用默认的 `PlanTenantAccessAuthorizer`：`feature` 按 `TenantStatusProvider` 返回的套餐配额判定，自定义策略名一律拒绝并告警，不会静默放行。`chaos.tenant.fail-closed=false` 时只告警、不拒绝。

WebFlux 注解控制器由 `ReactiveTenantPolicyWebFilter` 执行同样的规则，拒绝时返回统一 403（不使用 `TenantAccessDeniedHandler`）；函数式路由不受该注解约束。

该注解只约束接口调用准入，不授予跨租户数据读取权限。

### 与物理隔离动态数据源协作（`DATABASE` / `SCHEMA`）

`TenantDescriptor.isolationMode()` 返回的 `TenantIsolationMode`（`SHARED_SCHEMA` / `SCHEMA` / `DATABASE`）已与 `chaos-mybatis` 打通：当开启 `chaos.mybatis.tenant.routing-enabled=true` 并提供 `TenantDataSourceProvider` 时，`ChaosDynamicRoutingDataSource` 会按当前租户隔离模式自动切换独立物理库或执行连接级 Schema 切换，且 `ChaosTenantLineHandler` 会对确实路由到独立库或独立 Schema 的 `DATABASE` / `SCHEMA` 租户跳过行级 `tenant_id` SQL 改写（未开启路由、未解析出路由键或显式切到其他数据源时照常追加租户条件；详见 [多租户与数据权限指南](../guides/multi-tenant-guide.md)）。

### 线程上下文清理

`TenantContext` 已接入 `ContextPropagation.clearAll()`，chaos-web 的 `TraceFilter` 在请求结束时兜底清理；
即使业务代码 `TenantContext.set` 后忘记清理，也不会串到下一个复用该线程的请求。

### 临时进入某个租户

平台任务、匿名接口等需要在指定租户下执行一段逻辑时，用 `TenantContext.callAs` / `runAs`，结束或抛出异常后自动恢复原来的租户：

```java
User user = TenantContext.callAs(tenantId, () -> userRepository.findById(userId));
```

它只切换上下文，不校验租户状态，也不校验调用方能否访问该租户，由调用方先行检查。

## 核心模型

| 类型 | 说明 |
| --- | --- |
| TenantStatus | 租户状态，包含 ACTIVE、FROZEN、DISABLED、EXPIRED、DELETED、UNKNOWN |
| TenantIsolationMode | 隔离模式，包含 SHARED_SCHEMA、SCHEMA、DATABASE |
| TenantPlan | 套餐编码、名称、到期时间和配额 |
| TenantDescriptor | 租户运行态描述 |
| TenantStatusProvider | 租户状态查询端口 |
| TenantAccessValidator | 租户访问决策服务 |
| TenantContext | 当前线程租户治理上下文 |
| RequireTenantAccess | 声明应用自定义的接口租户访问策略 |
| TenantAccessAuthorizer | 应用解释策略名并执行访问判定的 SPI |
| TenantAccessDeniedHandler | 应用创建拒绝异常的 SPI |
| PlanTenantAccessAuthorizer | 默认判定器：特性按套餐配额判定，其他策略拒绝 |
| TenantPolicyAccessInterceptor | Spring MVC 策略执行器 |
| ReactiveTenantPolicyWebFilter | WebFlux 策略执行器 |

## 示例

```java
@Bean
TenantStatusProvider tenantStatusProvider(TenantRepository repository) {
    return tenantId -> repository.findById(tenantId)
            .map(tenant -> new TenantDescriptor(
                    tenant.id(),
                    tenant.status(),
                    new TenantPlan(tenant.planCode(), tenant.planName(), tenant.expiresAt(), tenant.quotas()),
                    tenant.isolationMode()
            ))
            .orElse(TenantDescriptor.unknown(tenantId));
}
```

## 与其他模块协作

- Gateway：入口处校验租户状态，不可访问租户返回 403。
- MyBatis：多租户插件优先读取 `TenantContext`，再回退到 `RequestContext`。
- Security：JWT 与 `LoginUser` 继续携带 tenantId，租户状态由 `TenantStatusProvider` 决策。
- Audit：租户拒绝会记录 `gateway.tenant.denied` 审计事件。

## 注意事项

- 默认 `NoopTenantStatusProvider` 只适合开发和单体样例；生产环境应替换为真实租户中心。租户中心把状态写入 Redis 时，配置 `chaos.tenant.redis-status.enabled=true` 与 `key-prefix` 即可，不用自己实现；Redis 不可用时租户状态为 `UNKNOWN`。
- 租户状态未知时建议 fail-closed，避免租户中心异常导致越权访问。
- 不要把租户持久化实体放进 `chaos-tenant`，数据库适配应放在业务系统或独立 adapter 模块。
- 生产模式下使用 `NoopTenantStatusProvider` 默认阻断启动，迁移期可配置 `chaos.production-safety.allow-unsafe-defaults=true`。
- 框架不负责创建租户表，也不提供租户后台管理 UI。
