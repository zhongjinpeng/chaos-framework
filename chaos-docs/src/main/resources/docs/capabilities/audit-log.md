# 登录日志、操作日志与数据变更记录

三类日志都写成审计事件（`chaos-audit` 的 `AuditEvent`），走同一条发布链路：异步发布、属性脱敏、可选写入 `chaos_audit_event` 表，
用同一个查询接口按动作前缀区分。

| 日志 | 动作 | 由谁产生 |
| --- | --- | --- |
| 登录日志 | `auth.login.success` / `auth.login.failure`（另有 `auth.refresh.*`、`auth.token.revoke`、`auth.session.kickout`） | 授权服务器自动记录 |
| 操作日志 | `operation.<模块>.<操作>` | 业务方法标注 `@OperationLog` |
| 数据变更 | 写在操作日志的 `changes` 属性中 | 实体标注 `@TrackChanges` |

## 存储、查询与保留期

```yaml
chaos:
  audit:
    async:
      enabled: true            # 异步发布，审计写入不拖慢业务请求
    jdbc:
      enabled: true            # 写入 chaos_audit_event（建表脚本：chaos-audit 的 db/chaos-audit-schema.sql，MySQL 见 db/mysql/）
      retention: 180d          # 过期分批删除；不配置则不清理
      cleanup-interval: 1h
```

保留期清理每轮最多删除 `cleanup-batch-size × 100` 条；存在 `DistributedLock` 时同一时刻只有一个实例清理。

查询使用 `JdbcAuditEventRepository`，结果按时间倒序、扩展属性为写入时已脱敏的值：

```java
// 某用户最近的登录记录
auditEventRepository.find(new AuditEventQuery(tenantId, userId, AuditAction.AUTH_LOGIN_PREFIX, null, null, null,
        new PageQuery(1, 20)));

// 本租户最近 7 天失败的操作
auditEventRepository.find(new AuditEventQuery(tenantId, null, AuditAction.OPERATION_PREFIX, AuditOutcome.FAILURE,
        now.minus(Duration.ofDays(7)), now, new PageQuery(1, 20)));
```

查询接口不随框架暴露 HTTP 端点：登录日志、操作日志通常只有管理员可见，由业务（或权限中心）按自己的权限模型提供接口。
日志量大或需要全文检索时，把审计事件接到日志平台（实现 `AuditEventPublisher`），业务库只保留短期数据。

## 登录日志

授权服务器在登录成功与失败时自动记录，字段：

| 字段 | 内容 |
| --- | --- |
| `principalId` / `tenantId` / `clientId` | 用户（失败时为空）、租户、OAuth2 客户端 |
| `ip` | 客户端 IP（按可信代理规则解析） |
| `reason` | 失败原因（账号服务给出的原始原因，只进审计不返回给前端） |
| 属性 `username`、`grantType`、`deviceId`、`userAgent` | 登录名、登录方式、设备、UA |

属性名常量见 `AuditAttributeKeys`。

## 操作日志

```java
@OperationLog(module = "order", action = "cancel",
        description = "取消订单 #{#command.orderNo()}，原因：#{#command.reason()}")
@Transactional
public void cancel(CancelOrderCommand command) { ... }
```

- 记录：用户、租户、traceId、IP、URI、耗时、结果；描述模板中 `#{...}` 可引用方法参数名、`#result`、`#error`。
- 模板只能读数据和调用实例方法，不能引用类型（`T(...)`）或创建对象；求值失败时记录原始模板，不影响业务。
- 失败时：业务拒绝（`BizException`）记录其提示，其他异常只记录类型（`errorType`），不把内部信息写进可查询的日志。
- 拦截器在事务之外：事务提交失败也记为失败。日志发布失败只记 WARN，不影响业务结果。
- 关闭：`chaos.audit.operation-log-enabled=false`。

## 数据变更记录

```java
@TrackChanges(value = "订单", ignore = {"remark"})
@TableName("t_order")
public class OrderEntity extends BaseEntity { ... }
```

在 `@OperationLog` 方法内，对该实体的 `insert`、`updateById`、`deleteById`（含逻辑删除）会记录字段级变更，写入操作日志的
`changes` 属性（JSON 数组，每项 `entity`、`entityId`、`type`、`fields[{field, before, after}]`）：

- 修改与删除前按主键查询一次旧值（经过 MyBatis 插件链，租户隔离照常生效）；修改只比较本次实际写入的非空字段，金额按数值比较。
- 审计字段、版本号、逻辑删除标记、租户字段不比较；值超过 200 字符截断；单个操作最多记录 50 条变更。
- 按条件批量更新与自定义 XML 中的 SQL 拿不到旧值，不记录；需要这类变更时在业务代码中显式描述到操作日志里。
- 不在 `@OperationLog` 范围内时拦截器直接放行，没有额外查询。

示例：`example-crm` 的积分发放申请（`PointsApprovalServiceImpl`、`PointsGrantRequestEntity`）。
