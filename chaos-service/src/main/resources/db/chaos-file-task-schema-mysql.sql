-- Chaos 异步文件任务（导入导出）MySQL 8.0+ 建表脚本
CREATE TABLE IF NOT EXISTS chaos_file_task (
    task_id VARCHAR(64) NOT NULL COMMENT '任务 ID',
    task_type VARCHAR(64) NOT NULL COMMENT '业务类型',
    tenant_id VARCHAR(128) NULL COMMENT '提交人租户',
    owner_id VARCHAR(128) NULL COMMENT '提交人用户 ID',
    status VARCHAR(16) NOT NULL COMMENT '状态（PENDING / RUNNING / SUCCEEDED / FAILED）',
    progress INT NOT NULL COMMENT '进度 0-100',
    file_name VARCHAR(255) NULL COMMENT '结果文件名',
    object_key VARCHAR(512) NULL COMMENT '结果文件对象存储 key',
    message VARCHAR(500) NULL COMMENT '结果说明或失败原因',
    instance_id VARCHAR(128) NULL COMMENT '执行节点实例标识',
    created_at DATETIME(3) NOT NULL COMMENT '提交时间',
    updated_at DATETIME(3) NOT NULL COMMENT '最近更新时间',
    PRIMARY KEY (task_id),
    KEY chaos_file_task_active_ix (status, updated_at),
    KEY chaos_file_task_owner_ix (tenant_id, owner_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='异步文件任务表';
