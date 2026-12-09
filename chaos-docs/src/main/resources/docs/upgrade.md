# 升级指南：1.0.0 → 1.0.1

本文集中列出升级时需要动手的地方：表结构、自定义 SPI 实现和需要确认的配置。行为变化的完整列表见仓库根目录
`CHANGELOG.md`「未发布 / 行为变更」。

## 1. 表结构

### 1.1 Outbox 表增加 `ordering_key`（可选）

新版建表脚本给 `chaos_mq_outbox` 增加了 `ordering_key` 列和索引。**不加这一列时行为与 1.0.0 相同**，只是不支持同键严格顺序。
需要按顺序键严格有序派发时，在已有表上执行：

MySQL 8 / MariaDB 10.6+：

```sql
alter table chaos_mq_outbox
    add column ordering_key varchar(255) null,
    add key idx_chaos_mq_outbox_ordering (ordering_key, status, id);
```

PostgreSQL：

```sql
alter table chaos_mq_outbox add column if not exists ordering_key varchar(255);
create index if not exists idx_chaos_mq_outbox_ordering on chaos_mq_outbox (ordering_key, status, id);
```

H2 / 其他数据库：

```sql
alter table chaos_mq_outbox add column if not exists ordering_key varchar(255);
create index if not exists idx_chaos_mq_outbox_ordering on chaos_mq_outbox (ordering_key, status, id);
```

注意：

- 加列后，只要消息带了顺序键（`MessageEnvelope#withOrderingKey`），同一键下更早的消息没发完，后面的消息就不会派发。
  不需要严格顺序时配置 `chaos.mq.outbox.strict-ordering=false`。
- 加列之前已经入库的消息 `ordering_key` 为空，不受影响。

### 1.2 Redis 延迟队列

`DelayQueueTemplate` 改用 ZSET + Lua 实现，启动时会自动把旧 `RDelayedQueue` 中的数据转移过来，不需要手工迁移。
滚动升级期间，旧版本实例无法消费新格式的消息，建议先停掉旧实例的消费，或一次性完成发布。

## 2. 自定义 SPI 实现

下列接口新增了默认方法，不覆盖也能编译运行，但会退回到较弱的语义：

| 接口 | 新方法 | 不覆盖时的后果 |
|---|---|---|
| `AuthorizationKickoutService` | `kickout(user, client, loginContext, retainedAuthorizationId)` | 互踢时可能把刚签发的新会话一起踢掉 |
| `LoginFailureLimiter` | `tryAcquireAttempt` / `releaseAttempt` | 并发登录可以绕过失败次数上限 |
| `IdempotentRepository` | `acquire(key, ttl, fingerprint)` | 开启载荷指纹时，加锁和指纹比较不是原子的，并发请求可能被误判为 422 |
| `FileTaskRepository` | `saveIfStatus(task, expected)` | 状态转换先读后写，不是原子的 |
| `ServiceTokenProvider` | `invalidate(String staleToken)` | 退回无参 `invalidate()`，并发 401 时可能连续清掉刚刷新的令牌 |

其他需要注意的 SPI 变化：

- 自定义 `RateLimiter` 需要读取新增的 `RateLimitContext#window()`。忽略它的实现会把"每小时 10 次"当成"每秒 10 次"，
  认证端点的短信、登录配额就形同虚设。
- 自定义 `MessagePublisher` 可能收到 `RawJsonPayload` 类型的载荷（派发实例加载不到载荷类时原样透传原始 JSON）。
- `RedisApiCredentialProvider.delete` 改为写墓碑，删除后不会被静态配置"复活"；要恢复静态兜底，请改用 `purge`。
- Saga 步骤失败时会补偿失败步骤本身，补偿实现必须能处理"正向操作没有发生"的情况；不需要时让
  `SagaStep#compensateOnFailure()` 返回 `false`。
- 自定义代码生成模板：`tableComment` 现在是 Javadoc 转义后的值，要放进字符串字面量请改用 `tableCommentLiteral`。

## 3. 需要确认的配置

- **业务单号 `date-pattern`**：粒度必须不粗于 `reset`、数字字段必须定宽，否则启动失败，见
  [业务单号](capabilities/business-number.md)。
- **授权服务器部署在代理后面**：必须配置 `chaos.authorization.trusted-proxies`（未配置时沿用
  `chaos.web.forwarding.trusted-proxies`）。认证端点配额默认启用并按客户端 IP 计数，不配置时所有用户共用代理 IP 的配额。
- **Outbox 抢占策略**：`auto` 只在 PostgreSQL 上、并且有管理同一 DataSource 的事务管理器时使用 `FOR UPDATE SKIP LOCKED`；MySQL / MariaDB 需显式配置 `claim-strategy=skip-locked`。
  想保持原来的行为，配置 `chaos.mq.outbox.claim-strategy=conditional-update`。
- **服务委托**：启用服务委托时，任一调用方的 `path-prefixes` 为空会导致启动失败；要放行全部路径，显式配置 `["/"]`。
- **ABAC `BETWEEN`**：原先写成 `["18:00","09:00"]` 这类下界大于上界的时间区间，现在表示跨午夜区间。
  其他类型（数字、日期）下界大于上界的策略现在会被拒绝。Redis 策略解析失败时回退到上一次成功加载的策略或本地快照，
  但两者都没有（例如新实例首次启动）时会拒绝所有受保护请求。升级前先用下面的命令找出这类策略并修正（key 按实际配置替换）：

  ```bash
  redis-cli --raw GET chaos:security:access:policies | jq -r '
    .[] | . as $p | (.conditions // [])[]
    | select(.operator == "BETWEEN" and (.values | length) == 2)
    | select((.values[0] | test("^[0-9]{2}:[0-9]{2}")) | not)
    | select(((.values[0] | tonumber? ) // .values[0]) > ((.values[1] | tonumber?) // .values[1]))
    | "\($p.id): \(.left) BETWEEN \(.values)"'
  ```

  有输出就说明对应策略需要把上下界对调（或改写成两条策略）后再升级。
- **定时任务最短持锁**：`chaos.job.lock.min-hold-time` 默认 `1s`，多实例下秒级或更密的任务可能跳过调度点，需要时调小或设为 `0`。
- **MQ 消费端租户信任**：外部可投递的 topic 应通过 `chaos.mq.consumer.trusted-topics` 排除在外，否则会从消息头还原租户和用户。

## 4. 数据与审计

- **审计字段**：能取到当前操作人时，插入会用当前操作人覆盖实体上已有的 `createdBy` / `updatedBy`。需要保留原值的数据迁移，
  请在没有登录上下文的线程里执行。
- **审计查询**：`JdbcAuditEventRepository.find()` 指定的租户与当前租户不一致时返回 `COMMON_FORBIDDEN`，跨租户查询改用
  `findAcrossTenants`。
- **Excel 导出**：不再在单元格内容前加 `'`，改用"引号前缀"单元格样式防公式注入。依赖导出内容带 `'` 的下游解析需要调整。

## 5. Kubernetes 参考清单

`deploy/k8s` 中的 Deployment 去掉了 `replicas`，副本数交给 HPA（`minReplicas: 2`）管理；HPA 只按 CPU 扩缩。
首次用新清单执行 `kubectl apply` 时，Kubernetes 会因为字段被移除把副本数短暂重置为 1，随后由 HPA 恢复到 2。
对线上影响敏感的话，先执行一次：

```bash
kubectl -n chaos-system apply view-last-applied deployment/<name> -o yaml \
  | sed '/^  replicas:/d' \
  | kubectl -n chaos-system apply set-last-applied -f -
```
