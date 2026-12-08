# 数据库表结构升级

框架不会自动修改业务库表结构。建表脚本在各模块的 `classpath:db/` 下，升级脚本在 `classpath:db/upgrade/` 下
（有意不放在 `db/migration`，避免被 Flyway 默认扫描并自动执行）。使用 Flyway / Liquibase 时，把需要的脚本复制到业务工程并纳入自己的版本序列。

## 从早期 1.0.0 构建升级

正式的 1.0.0 于 2026-12-09 发布，在此之前内部多次使用过同一版本号。用早期构建建过表的库按下表处理；首次使用的项目直接执行 `db/` 下的建表脚本。

| 表 | 变化 | 操作 |
| --- | --- | --- |
| `chaos_audit_event` | 新增索引 `idx_audit_tenant_occurred`；PostgreSQL 新表的 `occurred_at` 改为 `TIMESTAMPTZ` | 执行 `db/upgrade/chaos-audit-upgrade-from-early-1.0.0-{mysql,postgresql}.sql`；时区转换为可选步骤，见脚本内说明 |
| `chaos_mq_outbox` | 无变化 | 无 |
| `chaos_process_*` | 流程引擎重写，表结构与 JSON 快照格式均不兼容 | 见下文 |
| 单号、文件任务、授权服务器、Saga | 新增表 | 启用对应能力时执行 `db/` 下的建表脚本 |

### 流程表不能原地升级

早期构建只提供 H2 流程脚本，实例与任务的 JSON 快照由旧引擎写入，新引擎无法读取，因此没有提供转换脚本。已经在用的环境请：

1. 停止发起新流程，在旧版本上办结或取消全部未结束的实例。
2. 把旧的 `chaos_process_definition`、`chaos_process_instance`、`chaos_process_task`、`chaos_process_request` 重命名留档。索引名在 PostgreSQL 与 H2 中按 schema 唯一，旧索引需要一并重命名或删除，否则 `IF NOT EXISTS` 会跳过新索引。
3. 执行 `db/chaos-process-schema-{mysql,postgresql,h2}.sql` 建新表，再启动新版本。

## 维护约定

修改 `db/*.sql` 中已发布的表时，必须同时在同模块 `db/upgrade/` 增加升级脚本、更新本页，并在 `CHANGELOG.md` 说明。
