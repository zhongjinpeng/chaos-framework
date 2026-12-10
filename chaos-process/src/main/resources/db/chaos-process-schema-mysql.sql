-- Chaos 流程引擎 MySQL 8.0+ 建表脚本（utf8mb4）
CREATE TABLE IF NOT EXISTS chaos_process_definition (
    tenant_id VARCHAR(128) NOT NULL COMMENT '租户（共享定义为空串）',
    process_code VARCHAR(128) NOT NULL COMMENT '流程编码',
    definition_version INT NOT NULL COMMENT '定义版本',
    definition_json LONGTEXT NOT NULL COMMENT '定义 JSON 快照',
    PRIMARY KEY (tenant_id, process_code, definition_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='流程定义';

CREATE TABLE IF NOT EXISTS chaos_process_instance (
    instance_id VARCHAR(64) NOT NULL COMMENT '实例 ID',
    tenant_id VARCHAR(128) NOT NULL COMMENT '租户',
    process_code VARCHAR(128) NOT NULL COMMENT '流程编码',
    definition_version INT NOT NULL COMMENT '定义版本',
    business_type VARCHAR(128) NOT NULL COMMENT '业务类型',
    business_id VARCHAR(128) NOT NULL COMMENT '业务单据 ID',
    status VARCHAR(16) NOT NULL COMMENT '状态（RUNNING / SUSPENDED / COMPLETED / CANCELLED）',
    running_marker VARCHAR(16) NULL COMMENT '未结束为 RUNNING，结束后为 NULL',
    started_by VARCHAR(128) NULL COMMENT '发起人',
    started_at DATETIME(3) NOT NULL COMMENT '发起时间',
    ended_at DATETIME(3) NULL COMMENT '结束时间',
    version BIGINT NOT NULL COMMENT '版本号',
    instance_json LONGTEXT NOT NULL COMMENT '实例 JSON 快照',
    PRIMARY KEY (instance_id),
    UNIQUE KEY chaos_process_active_uq (tenant_id, process_code, business_type, business_id, running_marker),
    KEY chaos_process_started_ix (tenant_id, started_by, started_at),
    KEY idx_process_instance_status_ended (status, ended_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='流程实例';

CREATE TABLE IF NOT EXISTS chaos_process_task (
    task_id VARCHAR(64) NOT NULL COMMENT '任务 ID',
    instance_id VARCHAR(64) NOT NULL COMMENT '实例 ID',
    tenant_id VARCHAR(128) NOT NULL COMMENT '租户',
    node_key VARCHAR(128) NOT NULL COMMENT '节点',
    group_id VARCHAR(64) NULL COMMENT '会签分组',
    status VARCHAR(16) NOT NULL COMMENT '状态（READY / CLAIMED / COMPLETED / CANCELLED）',
    assignee_id VARCHAR(128) NULL COMMENT '办理人',
    claim_expires_at DATETIME(3) NULL COMMENT '领取租约到期时间',
    due_at DATETIME(3) NULL COMMENT '办理时限',
    overdue TINYINT(1) NOT NULL COMMENT '是否已超时',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间',
    completed_at DATETIME(3) NULL COMMENT '办理时间',
    version BIGINT NOT NULL COMMENT '版本号',
    task_json LONGTEXT NOT NULL COMMENT '任务 JSON 快照',
    PRIMARY KEY (task_id),
    KEY chaos_process_task_instance_ix (instance_id, status),
    KEY chaos_process_task_assignee_ix (tenant_id, assignee_id, status),
    KEY chaos_process_task_tenant_status_ix (tenant_id, status, created_at),
    KEY chaos_process_task_group_ix (group_id),
    KEY chaos_process_task_due_ix (status, overdue, due_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='流程任务';

CREATE TABLE IF NOT EXISTS chaos_process_task_candidate (
    task_id VARCHAR(64) NOT NULL COMMENT '任务 ID',
    tenant_id VARCHAR(128) NOT NULL COMMENT '租户',
    candidate_type CHAR(1) NOT NULL COMMENT 'U 用户 / R 角色',
    candidate_id VARCHAR(128) NOT NULL COMMENT '用户 ID 或角色编码',
    PRIMARY KEY (task_id, candidate_type, candidate_id),
    KEY chaos_process_candidate_ix (tenant_id, candidate_type, candidate_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='流程任务候选人';

CREATE TABLE IF NOT EXISTS chaos_process_activity (
    seq BIGINT NOT NULL AUTO_INCREMENT COMMENT '写入顺序',
    activity_id VARCHAR(64) NOT NULL COMMENT '记录 ID',
    instance_id VARCHAR(64) NOT NULL COMMENT '实例 ID',
    tenant_id VARCHAR(128) NOT NULL COMMENT '租户',
    task_id VARCHAR(64) NULL COMMENT '任务 ID',
    node_key VARCHAR(128) NULL COMMENT '节点',
    activity_type VARCHAR(32) NOT NULL COMMENT '记录类型',
    operator_id VARCHAR(128) NULL COMMENT '操作人',
    event_name VARCHAR(128) NULL COMMENT '操作事件或网关分支',
    target_user_id VARCHAR(128) NULL COMMENT '转办、委派目标',
    comment_text VARCHAR(1000) NULL COMMENT '意见或原因',
    occurred_at DATETIME(3) NOT NULL COMMENT '发生时间',
    PRIMARY KEY (activity_id),
    UNIQUE KEY chaos_process_activity_seq_uq (seq),
    KEY chaos_process_activity_ix (instance_id, occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='流程流转历史';

CREATE TABLE IF NOT EXISTS chaos_process_request (
    tenant_id VARCHAR(128) NOT NULL COMMENT '租户',
    request_id VARCHAR(128) NOT NULL COMMENT '幂等请求号',
    request_type VARCHAR(16) NOT NULL COMMENT '操作类型（START / COMPLETE）',
    entity_id VARCHAR(64) NOT NULL COMMENT '结果实例或任务 ID',
    fingerprint LONGTEXT NOT NULL COMMENT '命令指纹',
    PRIMARY KEY (tenant_id, request_id),
    KEY idx_process_request_type_entity (request_type, entity_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='流程幂等请求';

CREATE TABLE IF NOT EXISTS chaos_saga_instance (
    saga_id VARCHAR(64) NOT NULL COMMENT 'Saga 实例标识',
    saga_name VARCHAR(128) NOT NULL COMMENT 'Saga 名称，对应 SagaDefinition#name',
    tenant_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '租户标识',
    user_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '用户标识',
    trace_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '链路追踪标识',
    status VARCHAR(32) NOT NULL COMMENT '状态（RUNNING / COMPLETED / COMPENSATING / COMPENSATED / COMPENSATION_FAILED）',
    completed_steps VARCHAR(2000) NOT NULL COMMENT '已执行步骤，逗号分隔',
    compensated_steps VARCHAR(2000) NOT NULL COMMENT '已补偿步骤，逗号分隔',
    context_data LONGTEXT NULL COMMENT '编码后的上下文',
    last_error VARCHAR(1024) NULL COMMENT '最近一次失败摘要',
    attempts INT NOT NULL COMMENT '补偿失败次数',
    version BIGINT NOT NULL COMMENT '乐观锁版本号',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间',
    updated_at DATETIME(3) NOT NULL COMMENT '最近更新时间',
    PRIMARY KEY (saga_id),
    KEY chaos_saga_recoverable_ix (status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='Saga 实例表';
