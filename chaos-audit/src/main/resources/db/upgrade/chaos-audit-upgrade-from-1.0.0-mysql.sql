-- chaos_audit_event：从 1.0.0 升级（MySQL 8.0+）。只需执行一次；索引已存在时会报 Duplicate key name，可忽略。
-- 大表建索引请在低峰执行。
CREATE INDEX idx_audit_tenant_occurred ON chaos_audit_event (tenant_id, occurred_at);
