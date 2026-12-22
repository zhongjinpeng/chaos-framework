# 业务单号

生成给人看的业务单号，如 `ORD20261205000123`（前缀 + 日期 + 定长流水）。主键仍用雪花 ID（`chaos-core` 的 `IdGenerator`，`chaos-mybatis` 提供实现），
单号作为业务字段，并在表上加唯一约束兜底。

## 配置

```yaml
chaos:
  number:
    store: redis               # memory（仅开发）| redis | jdbc
    zone: Asia/Shanghai        # 日期与重置周期按此时区计算，所有实例必须一致
    rules:
      order:
        prefix: ORD
        date-pattern: yyyyMMdd # 为空表示不含日期
        sequence-length: 6     # 不足左补 0，超出时按实际位数输出
        reset: daily           # never | daily | monthly | yearly
        tenant-scoped: true    # 按租户分别计数
      contract:
        prefix: HT-
        date-pattern: ""
        reset: never
```

```java
String orderNo = businessNumberGenerator.next("order");           // 使用当前请求的租户
String orderNo = businessNumberGenerator.next("order", tenantId); // 定时任务、MQ 消费中显式传租户
```

## 计数器存储

| 存储 | 实现 | 连续性 | 前提 |
| --- | --- | --- | --- |
| `redis` | `RedisSequenceStore`，`INCR`，周期结束后 key 自动过期 | 连续 | `chaos-redis-starter`；Redis 必须开启 AOF，否则 Redis 重启后从 1 开始会重复 |
| `jdbc` | `JdbcSequenceStore`，按号段（默认 100 个）在独立事务中分配 | 重启后跳号，不重复；`step: 1` 时连续 | `chaos_sequence` 表（执行 `chaos-service` 中的 `db/chaos-sequence-schema-{mysql,postgresql,h2}.sql`） |
| `memory` | `InMemorySequenceStore` | — | 仅开发；生产模式下启动失败 |

`date-pattern` 在启动时校验，不合格直接启动失败：

- 粒度不能比 `reset` 粗：`daily` 需要年月日（如 `yyyyMMdd`，`yyDDD` 也可以），`monthly` 需要年月，`yearly` 需要年，`never` 不限。否则计数器每天归零、单号里却看不出日期，第二天会生成与前一天相同的单号。
- 数字字段必须定宽（`yyyy`/`yy`、`MM`、`dd`、`HH` 等）。`yyyyMd` 这类格式会让 2026-1-11 和 2026-11-1 都变成 `2026111`。

计数器 key 为 `bizno:<规则>[:<租户>]:<周期>`，周期由 `reset` 决定（每天为 `20261205`），跨周期自动从 1 开始。每次取号上报治理指标 `chaos.number.generated`（标签 `rule`、`outcome`：`success` / `failure`）。

## 边界

- 单号不保证全局严格递增（多个实例并发取号时先取到的未必先落库）；需要严格顺序的场景按落库时间排序。
- JDBC 号段表中旧周期的行默认不删除，数量是“规则数 × 租户数 × 周期数”；设置 `chaos.number.jdbc.retention`（至少 2 天，4.4.0+）后定时清理，永不重置的规则不受影响。
- `zone` 未配置时跟随 JVM 默认时区（容器镜像常为 UTC），日期段与按日/月重置会在当地 8 点等时刻切换；生产模式下未配置会在启动时记录 WARN，建议显式配置。
- `jdbc` 存储在 `REQUIRES_NEW` 独立事务中分配号段：在业务事务内取号时同一线程会同时占用两个数据库连接，连接池大小需按并发取号数留出余量；业务事务回滚不会退回已分配的号。
- 选择的存储缺少基础设施（如 `store: redis` 却没有 Redis 连接）时启动失败并说明原因。

## 示例

`chaos-examples/example-crm` 的积分发放申请单号（`PointsApprovalServiceImpl`，规则 `chaos.number.rules.points-grant`）：`PG` + 日期 + 4 位流水，按租户、按天重置。
