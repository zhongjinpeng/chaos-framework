-- Chaos 异步文件任务（导入导出）PostgreSQL 建表脚本
CREATE TABLE IF NOT EXISTS chaos_file_task (
    task_id VARCHAR(64) PRIMARY KEY,
    task_type VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(128),
    owner_id VARCHAR(128),
    status VARCHAR(16) NOT NULL,
    progress INTEGER NOT NULL,
    file_name VARCHAR(255),
    object_key VARCHAR(512),
    message VARCHAR(500),
    instance_id VARCHAR(128),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS chaos_file_task_active_ix ON chaos_file_task (status, updated_at);
CREATE INDEX IF NOT EXISTS chaos_file_task_owner_ix ON chaos_file_task (tenant_id, owner_id, created_at);
