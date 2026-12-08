-- chaos_audit_event：从 2026-12-09 之前的早期 1.0.0 构建升级（PostgreSQL）。可重复执行。
-- 大表请改用 CREATE INDEX CONCURRENTLY，并在事务外执行。
CREATE INDEX IF NOT EXISTS idx_audit_tenant_occurred ON chaos_audit_event (tenant_id, occurred_at);

-- 可选：新建表的 occurred_at 为 TIMESTAMPTZ，早期构建为不带时区的 TIMESTAMP。
-- 旧数据按写入时应用 JVM 的默认时区保存，转换前必须把下面的时区改为实际值，否则历史时间会整体偏移。
-- 该语句会重写整张表并锁表。
-- ALTER TABLE chaos_audit_event
--     ALTER COLUMN occurred_at TYPE TIMESTAMPTZ USING occurred_at AT TIME ZONE 'Asia/Shanghai';
