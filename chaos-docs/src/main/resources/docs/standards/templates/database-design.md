# <服务名> 数据库设计

| 项 | 内容 |
| --- | --- |
| 服务 | `<spring.application.name>` |
| 状态 | 草稿 |
| 负责人 | <姓名> |
| 评审人 | <姓名> |
| 最后更新 | <YYYY-MM-DD> |
| 关联 | <服务设计> |

## 1. 概览

| 项 | 内容 |
| --- | --- |
| 数据库 | <MySQL 8 / PostgreSQL 16> |
| 多租户模式 | <共享库行级隔离（`tenant_id`）/ 独立库> |
| DDL 脚本 | `<src/main/resources/db/schema.sql>` |
| 变更脚本 | `<src/main/resources/db/upgrade/V<版本>__<说明>.sql>` |

```mermaid
erDiagram
    BIZ_ORDER ||--o{ BIZ_ORDER_ITEM : contains
```

## 2. 公共列

继承 `BaseEntity` 的表统一包含以下列，各表不再重复说明：

| 列 | 类型 | 说明 |
| --- | --- | --- |
| `created_by` / `updated_by` | `VARCHAR(64)` | 创建人 / 最后修改人，自动填充 |
| `created_at` / `updated_at` | `TIMESTAMP` | 创建 / 最后修改时间，自动填充 |
| `deleted` | `INTEGER NOT NULL DEFAULT 0` | 逻辑删除标记，0 为有效 |
| `tenant_id` | `VARCHAR(64) NOT NULL` | 租户 ID（共享库多租户时必须） |
| `version` | `BIGINT NOT NULL DEFAULT 0` | 乐观锁（需要并发防覆盖时） |

## 3. 表设计

### 3.1 `<biz_order>`：<订单>

| 列 | 类型 | 可空 | 默认值 | 说明 |
| --- | --- | --- | --- | --- |
| `id` | `BIGINT` | 否 | 雪花 ID | 主键 |
| `order_no` | `VARCHAR(64)` | 否 | — | 订单编号 |
| `amount` | `DECIMAL(18,2)` | 否 | — | 金额，单位：元 |
| `status` | `VARCHAR(32)` | 否 | — | 取值：CREATED / PAID / CANCELED |

| 索引 | 列 | 类型 | 用途 |
| --- | --- | --- | --- |
| `uk_biz_order_no` | `(tenant_id, order_no)` | 唯一 | 防重复下单 |
| `idx_biz_order_buyer` | `(tenant_id, buyer_id, created_at)` | 普通 | 买家订单分页 |

| 项 | 内容 |
| --- | --- |
| 数据量预估 | <每日新增、一年总量> |
| 归档策略 | <超过 N 个月归档至历史表> |
| 敏感列 | <`buyer_mobile` 加密存储 / 出参脱敏> |

## 4. 变更与回滚

<本次表结构变更的执行顺序、是否锁表、回滚脚本、对旧版本代码的兼容（先加列后用列，先停用后删列）。>

## 变更记录

| 日期 | 内容 | 变更人 |
| --- | --- | --- |
| <YYYY-MM-DD> | 初稿 | <姓名> |
