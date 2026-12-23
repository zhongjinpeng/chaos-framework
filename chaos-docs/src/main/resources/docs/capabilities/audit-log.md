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
      enabled: true            # 异步发布（事务内 SUCCESS 事件经 TransactionalAuditDeferral 延迟到提交后入队）
    jdbc:
      enabled: true            # 写入 chaos_audit_event（多方言建表脚本：db/chaos-audit-schema-{mysql,postgresql,h2}.sql）
      retention: 180d          # 过期分批删除；不配置则不清理
      cleanup-interval: 1h
      query-endpoint:
        enabled: false         # 可选：设为 true 在独立内部管理端口 9090 暴露 /actuator/chaosAuditEvents
```

保留期清理每轮最多删除 `cleanup-batch-size × 100` 条；存在 `DistributedLock` 时同一时刻只有一个实例清理。

查询使用 `JdbcAuditEventRepository`，结果按时间倒序、扩展属性（含嵌套 JSON，经 `JsonValueSanitizer` 递归清洗）为写入时已脱敏的值：

```java
// 某用户最近的登录记录
auditEventRepository.find(new AuditEventQuery(tenantId, userId, AuditAction.AUTH_LOGIN_PREFIX, null, null, null,
        new PageQuery(1, 20)));

// 本租户最近 7 天失败的操作
auditEventRepository.find(new AuditEventQuery(tenantId, null, AuditAction.OPERATION_PREFIX, AuditOutcome.FAILURE,
        now.minus(Duration.ofDays(7)), now, new PageQuery(1, 20)));
```

面向终端租户管理员的业务审计查询接口由业务按自身权限模型封装；面向平台运维排障可按需在独立内部管理端口（`management.server.port: 9090`）开启 `chaos.audit.jdbc.query-endpoint.enabled=true` 使用 `/actuator/chaosAuditEvents` 跨租户检索。日志量极大或需全文检索时，可将 `AuditEventPublisher` 对接日志平台或 MQ，业务库只保留近期热数据。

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
        description = "取消订单 #{#command.orderNo()}，原因：#{#command.reason()}",
        targetType = "order", targetId = "#{#command.orderNo()}")
@Transactional
public void cancel(CancelOrderCommand command) { ... }
```

- 记录：用户、租户、traceId、IP、URI、耗时、结果；描述模板中 `#{...}` 可引用方法参数名、`#result`、`#error`。
- 操作对象：`targetType`、`targetId` 写入同名属性，用于按对象查询；`targetId` 与描述用同样的模板，新建操作引用 `#result`，求值失败或为空时不记录。`targetId` 原样写入、不脱敏，不要引用手机号等敏感信息。
- 模板只能读数据和调用实例方法，不能引用类型（`T(...)`）或创建对象；求值失败时记录原始模板，不影响业务。
- 失败时：业务拒绝（`BizException`）记录其提示，其他异常只记录类型（`errorType`），不把内部信息写进可查询的日志。
- 拦截器在事务之外：事务提交失败也记为失败。日志发布失败只记 WARN，不影响业务结果。
- 关闭：不标注 `@OperationLog` 即不记录；整体关闭审计用 `chaos.audit.enabled=false`（2.0.0 删除了单独的 `operation-log-enabled` 开关）。

## 数据变更记录

```java
@TrackChanges(value = "订单", ignore = {"remark"})
@TableName("t_order")
public class OrderEntity extends BaseEntity { ... }
```

在 `@OperationLog` 方法内，对该实体的 `insert`、`updateById`、`deleteById`（含逻辑删除）会记录字段级变更，写入操作日志的
`changes` 属性（JSON 数组，每项 `entity`、`entityId`、`type`、`fields[{field, before, after}]`）：

- 修改与删除前按主键查询一次旧值（绕过 MyBatis 一级缓存并经过插件链，租户隔离照常生效）；修改只比较本次实际写入的非空字段，金额按数值比较。
- **敏感与加密字段自动掩码脱敏**：`DataChangeInterceptor` 自动识别实体字段上的 `@Sensitive` 脱敏策略、`EncryptedStringTypeHandler` 加密类型处理器以及 `@BlindIndex` 盲索引列，在生成 `before` / `after` 变更快照时自动做掩码替换或跳过盲索引哈希列，**确保手机号、证件号、密钥等明文绝不泄露到审计表的 `changes` JSON 中**。
- 审计字段、版本号、逻辑删除标记、租户字段不比较；值超过 200 字符截断；单个操作最多记录 50 条变更。
- 按条件批量更新与自定义 XML 中的 SQL 拿不到旧值，不记录；需要这类变更时在业务代码中显式描述到操作日志里。
- 不在 `@OperationLog` 范围内时拦截器直接放行，没有额外查询。

示例：`example-crm` 的积分发放申请（`PointsApprovalServiceImpl`、`PointsGrantRequestEntity`）。
