-- Chaos 示例工程与框架全量治理表 MySQL 8.0+ 初始化脚本
-- 首次启动自动创建 chaos_auth / chaos_order / chaos_mall / chaos_crm 四库、chaos_app 应用账号授权、
-- 框架全部 MySQL 治理表（OAuth2、Outbox、Process/Saga、Audit、FileTask、Sequence）与示例业务表。

CREATE DATABASE IF NOT EXISTS chaos_auth CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS chaos_order CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS chaos_mall CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS chaos_crm CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

CREATE USER IF NOT EXISTS 'chaos_app'@'%' IDENTIFIED BY 'chaos_app';
GRANT ALL PRIVILEGES ON chaos_auth.* TO 'chaos_app'@'%';
GRANT ALL PRIVILEGES ON chaos_order.* TO 'chaos_app'@'%';
GRANT ALL PRIVILEGES ON chaos_mall.* TO 'chaos_app'@'%';
GRANT ALL PRIVILEGES ON chaos_crm.* TO 'chaos_app'@'%';
FLUSH PRIVILEGES;

-- ============================================================================
-- 1. chaos_auth：OAuth2 授权中心三张标准表 + 审计事件表
-- ============================================================================
USE chaos_auth;

CREATE TABLE IF NOT EXISTS oauth2_registered_client (
    id VARCHAR(100) NOT NULL,
    client_id VARCHAR(100) NOT NULL,
    client_id_issued_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    client_secret VARCHAR(200) DEFAULT NULL,
    client_secret_expires_at TIMESTAMP NULL DEFAULT NULL,
    client_name VARCHAR(200) NOT NULL,
    client_authentication_methods VARCHAR(1000) NOT NULL,
    authorization_grant_types VARCHAR(1000) NOT NULL,
    redirect_uris VARCHAR(1000) DEFAULT NULL,
    post_logout_redirect_uris VARCHAR(1000) DEFAULT NULL,
    scopes VARCHAR(1000) NOT NULL,
    client_settings VARCHAR(2000) NOT NULL,
    token_settings VARCHAR(2000) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_oauth2_registered_client_client_id (client_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS oauth2_authorization_consent (
    registered_client_id VARCHAR(100) NOT NULL,
    principal_name VARCHAR(200) NOT NULL,
    authorities VARCHAR(1000) NOT NULL,
    PRIMARY KEY (registered_client_id, principal_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS oauth2_authorization (
    id VARCHAR(100) NOT NULL,
    registered_client_id VARCHAR(100) NOT NULL,
    principal_name VARCHAR(200) NOT NULL,
    authorization_grant_type VARCHAR(100) NOT NULL,
    authorized_scopes VARCHAR(1000) DEFAULT NULL,
    attributes BLOB DEFAULT NULL,
    state VARCHAR(500) DEFAULT NULL,
    authorization_code_value BLOB DEFAULT NULL,
    authorization_code_issued_at TIMESTAMP NULL DEFAULT NULL,
    authorization_code_expires_at TIMESTAMP NULL DEFAULT NULL,
    authorization_code_metadata BLOB DEFAULT NULL,
    access_token_value BLOB DEFAULT NULL,
    access_token_issued_at TIMESTAMP NULL DEFAULT NULL,
    access_token_expires_at TIMESTAMP NULL DEFAULT NULL,
    access_token_metadata BLOB DEFAULT NULL,
    access_token_type VARCHAR(100) DEFAULT NULL,
    access_token_scopes VARCHAR(1000) DEFAULT NULL,
    oidc_id_token_value BLOB DEFAULT NULL,
    oidc_id_token_issued_at TIMESTAMP NULL DEFAULT NULL,
    oidc_id_token_expires_at TIMESTAMP NULL DEFAULT NULL,
    oidc_id_token_metadata BLOB DEFAULT NULL,
    refresh_token_value BLOB DEFAULT NULL,
    refresh_token_issued_at TIMESTAMP NULL DEFAULT NULL,
    refresh_token_expires_at TIMESTAMP NULL DEFAULT NULL,
    refresh_token_metadata BLOB DEFAULT NULL,
    user_code_value BLOB DEFAULT NULL,
    user_code_issued_at TIMESTAMP NULL DEFAULT NULL,
    user_code_expires_at TIMESTAMP NULL DEFAULT NULL,
    user_code_metadata BLOB DEFAULT NULL,
    device_code_value BLOB DEFAULT NULL,
    device_code_issued_at TIMESTAMP NULL DEFAULT NULL,
    device_code_expires_at TIMESTAMP NULL DEFAULT NULL,
    device_code_metadata BLOB DEFAULT NULL,
    PRIMARY KEY (id),
    KEY idx_oauth2_authorization_principal (principal_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS chaos_audit_event (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    action VARCHAR(128) NOT NULL COMMENT '审计动作编码',
    outcome VARCHAR(32) NOT NULL COMMENT '执行结果',
    principal_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '主体 ID',
    tenant_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '租户 ID',
    client_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '客户端 ID',
    trace_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '链路追踪 ID',
    ip VARCHAR(64) NOT NULL DEFAULT '' COMMENT '客户端 IP',
    uri VARCHAR(512) NOT NULL DEFAULT '' COMMENT '请求 URI',
    reason VARCHAR(512) NOT NULL DEFAULT '' COMMENT '失败或拒绝原因',
    occurred_at DATETIME(3) NOT NULL COMMENT '事件发生时间',
    attributes JSON NOT NULL COMMENT '已脱敏扩展属性',
    PRIMARY KEY (id),
    KEY idx_chaos_audit_event_occurred_at (occurred_at),
    KEY idx_chaos_audit_event_trace_id (trace_id),
    KEY idx_chaos_audit_event_principal_id (principal_id),
    KEY idx_chaos_audit_event_tenant_id (tenant_id),
    KEY idx_audit_tenant_occurred (tenant_id, occurred_at),
    KEY idx_chaos_audit_event_action (action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='chaos 审计事件表';

-- ============================================================================
-- 2. chaos_order：订单业务表 + 框架治理表（Outbox / Audit / FileTask / Sequence / Process & Saga）
-- ============================================================================
USE chaos_order;

CREATE TABLE IF NOT EXISTS biz_order (
    id BIGINT NOT NULL PRIMARY KEY COMMENT '订单主键',
    order_no VARCHAR(64) NOT NULL COMMENT '订单编号',
    tenant_id VARCHAR(64) NOT NULL COMMENT '租户ID',
    buyer_id VARCHAR(64) NOT NULL COMMENT '买家用户ID',
    amount DECIMAL(18, 2) NOT NULL COMMENT '订单总金额',
    status VARCHAR(32) NOT NULL COMMENT '订单状态',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_by VARCHAR(64) NULL COMMENT '创建人',
    created_at DATETIME(3) NULL COMMENT '创建时间',
    updated_by VARCHAR(64) NULL COMMENT '更新人',
    updated_at DATETIME(3) NULL COMMENT '更新时间',
    deleted INT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记',
    UNIQUE KEY uk_biz_order_no (tenant_id, order_no),
    KEY idx_biz_order_buyer (tenant_id, buyer_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单主表';

INSERT IGNORE INTO biz_order (id, order_no, tenant_id, buyer_id, amount, status, version, created_by, created_at, updated_by, updated_at, deleted)
VALUES
    (1000000000000000001, 'A-20260524-0001', 'tenant-a', '10001', 128.50, 'CREATED', 0, 'system', NOW(3), 'system', NOW(3), 0),
    (1000000000000000002, 'A-20260524-0002', 'tenant-a', '10003', 66.00, 'PAID', 0, 'system', NOW(3), 'system', NOW(3), 0),
    (1000000000000000003, 'B-20260524-0001', 'tenant-b', '10002', 319.90, 'CREATED', 0, 'system', NOW(3), 'system', NOW(3), 0),
    (1000000000000000004, 'B-20260524-0002', 'tenant-b', '10004', 45.80, 'CANCELED', 0, 'system', NOW(3), 'system', NOW(3), 0);

CREATE TABLE IF NOT EXISTS chaos_mq_outbox (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    message_id VARCHAR(128) NOT NULL,
    topic VARCHAR(255) NOT NULL,
    tag VARCHAR(128) NULL,
    payload_json LONGTEXT NOT NULL,
    headers_json TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    retry_times INT NOT NULL DEFAULT 0,
    next_retry_at DATETIME(3) NULL,
    claimed_at DATETIME(3) NULL,
    claim_owner VARCHAR(128) NULL,
    last_error VARCHAR(1024) NULL,
    ordering_key VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_chaos_mq_outbox_message_id (message_id),
    KEY idx_chaos_mq_outbox_due (status, next_retry_at, created_at),
    KEY idx_chaos_mq_outbox_claimed (status, claimed_at),
    KEY idx_chaos_mq_outbox_updated (status, updated_at),
    KEY idx_chaos_mq_outbox_ordering (ordering_key, status, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS chaos_audit_event (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    action VARCHAR(128) NOT NULL COMMENT '审计动作编码',
    outcome VARCHAR(32) NOT NULL COMMENT '执行结果',
    principal_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '主体 ID',
    tenant_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '租户 ID',
    client_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '客户端 ID',
    trace_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '链路追踪 ID',
    ip VARCHAR(64) NOT NULL DEFAULT '' COMMENT '客户端 IP',
    uri VARCHAR(512) NOT NULL DEFAULT '' COMMENT '请求 URI',
    reason VARCHAR(512) NOT NULL DEFAULT '' COMMENT '失败或拒绝原因',
    occurred_at DATETIME(3) NOT NULL COMMENT '事件发生时间',
    attributes JSON NOT NULL COMMENT '已脱敏扩展属性',
    PRIMARY KEY (id),
    KEY idx_chaos_audit_event_occurred_at (occurred_at),
    KEY idx_chaos_audit_event_trace_id (trace_id),
    KEY idx_chaos_audit_event_principal_id (principal_id),
    KEY idx_chaos_audit_event_tenant_id (tenant_id),
    KEY idx_audit_tenant_occurred (tenant_id, occurred_at),
    KEY idx_chaos_audit_event_action (action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='chaos 审计事件表';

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

CREATE TABLE IF NOT EXISTS chaos_sequence (
    seq_key VARCHAR(200) NOT NULL COMMENT '计数器 key：bizno:<规则>[:<租户>]:<周期>',
    current_value BIGINT NOT NULL COMMENT '已分配的最大值',
    PRIMARY KEY (seq_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='业务单号号段';

-- ============================================================================
-- 3. chaos_mall：商城 Saga 编排、可靠消息 Outbox 与全套治理表
-- ============================================================================
USE chaos_mall;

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

CREATE TABLE IF NOT EXISTS chaos_mq_outbox (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    message_id VARCHAR(128) NOT NULL,
    topic VARCHAR(255) NOT NULL,
    tag VARCHAR(128) NULL,
    payload_json LONGTEXT NOT NULL,
    headers_json TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    retry_times INT NOT NULL DEFAULT 0,
    next_retry_at DATETIME(3) NULL,
    claimed_at DATETIME(3) NULL,
    claim_owner VARCHAR(128) NULL,
    last_error VARCHAR(1024) NULL,
    ordering_key VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_chaos_mq_outbox_message_id (message_id),
    KEY idx_chaos_mq_outbox_due (status, next_retry_at, created_at),
    KEY idx_chaos_mq_outbox_claimed (status, claimed_at),
    KEY idx_chaos_mq_outbox_updated (status, updated_at),
    KEY idx_chaos_mq_outbox_ordering (ordering_key, status, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS chaos_audit_event (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    action VARCHAR(128) NOT NULL COMMENT '审计动作编码',
    outcome VARCHAR(32) NOT NULL COMMENT '执行结果',
    principal_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '主体 ID',
    tenant_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '租户 ID',
    client_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '客户端 ID',
    trace_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '链路追踪 ID',
    ip VARCHAR(64) NOT NULL DEFAULT '' COMMENT '客户端 IP',
    uri VARCHAR(512) NOT NULL DEFAULT '' COMMENT '请求 URI',
    reason VARCHAR(512) NOT NULL DEFAULT '' COMMENT '失败或拒绝原因',
    occurred_at DATETIME(3) NOT NULL COMMENT '事件发生时间',
    attributes JSON NOT NULL COMMENT '已脱敏扩展属性',
    PRIMARY KEY (id),
    KEY idx_chaos_audit_event_occurred_at (occurred_at),
    KEY idx_chaos_audit_event_trace_id (trace_id),
    KEY idx_chaos_audit_event_principal_id (principal_id),
    KEY idx_chaos_audit_event_tenant_id (tenant_id),
    KEY idx_audit_tenant_occurred (tenant_id, occurred_at),
    KEY idx_chaos_audit_event_action (action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='chaos 审计事件表';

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

CREATE TABLE IF NOT EXISTS chaos_sequence (
    seq_key VARCHAR(200) NOT NULL COMMENT '计数器 key：bizno:<规则>[:<租户>]:<周期>',
    current_value BIGINT NOT NULL COMMENT '已分配的最大值',
    PRIMARY KEY (seq_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='业务单号号段';

-- ============================================================================
-- 4. chaos_crm：CRM 业务表 + 流程引擎/Saga 全套表 + Outbox / Audit / FileTask / Sequence
-- ============================================================================
USE chaos_crm;

CREATE TABLE IF NOT EXISTS crm_customer (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '客户主键',
    tenant_id VARCHAR(64) NOT NULL COMMENT '租户ID',
    customer_code VARCHAR(64) NOT NULL COMMENT '客户编码',
    name VARCHAR(128) NOT NULL COMMENT '客户名称',
    mobile VARCHAR(32) NOT NULL COMMENT '手机号',
    level VARCHAR(32) NOT NULL COMMENT '客户等级',
    status VARCHAR(32) NOT NULL COMMENT '客户状态',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_by VARCHAR(64) NULL COMMENT '创建人',
    created_at DATETIME(3) NULL COMMENT '创建时间',
    updated_by VARCHAR(64) NULL COMMENT '更新人',
    updated_at DATETIME(3) NULL COMMENT '更新时间',
    deleted INT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记',
    UNIQUE KEY uk_crm_customer_code (tenant_id, customer_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='CRM 客户主表';

CREATE TABLE IF NOT EXISTS crm_points_ledger (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '积分流水主键',
    tenant_id VARCHAR(64) NOT NULL COMMENT '租户ID',
    customer_id BIGINT NOT NULL COMMENT '客户ID',
    delta_points INT NOT NULL COMMENT '积分变动值',
    reason VARCHAR(64) NOT NULL COMMENT '变动原因',
    ref_biz_no VARCHAR(64) NOT NULL COMMENT '关联业务单号',
    created_by VARCHAR(64) NULL COMMENT '创建人',
    created_at DATETIME(3) NULL COMMENT '创建时间',
    updated_by VARCHAR(64) NULL COMMENT '更新人',
    updated_at DATETIME(3) NULL COMMENT '更新时间',
    deleted INT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记',
    KEY idx_crm_points_customer (customer_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='客户积分流水表';

CREATE TABLE IF NOT EXISTS crm_points_grant_request (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '积分发放申请主键',
    tenant_id VARCHAR(64) NOT NULL COMMENT '租户ID',
    request_no VARCHAR(32) NOT NULL COMMENT '申请单号',
    customer_id BIGINT NOT NULL COMMENT '客户ID',
    points INT NOT NULL COMMENT '申请发放积分',
    reason VARCHAR(64) NOT NULL COMMENT '发放原因',
    ref_biz_no VARCHAR(64) NOT NULL COMMENT '关联业务单号',
    status VARCHAR(32) NOT NULL COMMENT '审批状态',
    process_instance_id VARCHAR(64) NULL COMMENT '流程引擎实例ID',
    created_by VARCHAR(64) NULL COMMENT '创建人',
    created_at DATETIME(3) NULL COMMENT '创建时间',
    updated_by VARCHAR(64) NULL COMMENT '更新人',
    updated_at DATETIME(3) NULL COMMENT '更新时间',
    deleted INT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记',
    UNIQUE KEY uk_crm_points_grant_request_no (tenant_id, request_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='积分发放审批申请表';

CREATE TABLE IF NOT EXISTS crm_after_sale_ticket (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '售后工单主键',
    tenant_id VARCHAR(64) NOT NULL COMMENT '租户ID',
    ticket_no VARCHAR(64) NOT NULL COMMENT '工单号',
    customer_id BIGINT NOT NULL COMMENT '客户ID',
    order_no VARCHAR(64) NOT NULL COMMENT '关联订单号',
    order_amount DECIMAL(18, 2) NOT NULL COMMENT '订单金额',
    care_points INT NOT NULL DEFAULT 0 COMMENT '关怀积分',
    issue_summary VARCHAR(512) NOT NULL COMMENT '问题摘要',
    status VARCHAR(32) NOT NULL COMMENT '工单状态',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_by VARCHAR(64) NULL COMMENT '创建人',
    created_at DATETIME(3) NULL COMMENT '创建时间',
    updated_by VARCHAR(64) NULL COMMENT '更新人',
    updated_at DATETIME(3) NULL COMMENT '更新时间',
    deleted INT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记',
    UNIQUE KEY uk_crm_ticket_no (tenant_id, ticket_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='售后关怀工单表';

INSERT IGNORE INTO crm_customer (id, tenant_id, customer_code, name, mobile, level, status, version, created_by, created_at, updated_by, updated_at, deleted)
VALUES (1001, 'tenant-a', 'CUST-INIT-001', '李四', '13900139000', 'VIP', 'ACTIVE', 0, 'system', NOW(3), 'system', NOW(3), 0);

INSERT IGNORE INTO crm_points_ledger (id, tenant_id, customer_id, delta_points, reason, ref_biz_no, created_by, created_at, updated_by, updated_at, deleted)
VALUES (2001, 'tenant-a', 1001, 200, 'NEW_CUSTOMER_WELCOME', 'REG-CUST-INIT-001', 'system', NOW(3), 'system', NOW(3), 0);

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

CREATE TABLE IF NOT EXISTS chaos_mq_outbox (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    message_id VARCHAR(128) NOT NULL,
    topic VARCHAR(255) NOT NULL,
    tag VARCHAR(128) NULL,
    payload_json LONGTEXT NOT NULL,
    headers_json TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    retry_times INT NOT NULL DEFAULT 0,
    next_retry_at DATETIME(3) NULL,
    claimed_at DATETIME(3) NULL,
    claim_owner VARCHAR(128) NULL,
    last_error VARCHAR(1024) NULL,
    ordering_key VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_chaos_mq_outbox_message_id (message_id),
    KEY idx_chaos_mq_outbox_due (status, next_retry_at, created_at),
    KEY idx_chaos_mq_outbox_claimed (status, claimed_at),
    KEY idx_chaos_mq_outbox_updated (status, updated_at),
    KEY idx_chaos_mq_outbox_ordering (ordering_key, status, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS chaos_audit_event (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    action VARCHAR(128) NOT NULL COMMENT '审计动作编码',
    outcome VARCHAR(32) NOT NULL COMMENT '执行结果',
    principal_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '主体 ID',
    tenant_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '租户 ID',
    client_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '客户端 ID',
    trace_id VARCHAR(128) NOT NULL DEFAULT '' COMMENT '链路追踪 ID',
    ip VARCHAR(64) NOT NULL DEFAULT '' COMMENT '客户端 IP',
    uri VARCHAR(512) NOT NULL DEFAULT '' COMMENT '请求 URI',
    reason VARCHAR(512) NOT NULL DEFAULT '' COMMENT '失败或拒绝原因',
    occurred_at DATETIME(3) NOT NULL COMMENT '事件发生时间',
    attributes JSON NOT NULL COMMENT '已脱敏扩展属性',
    PRIMARY KEY (id),
    KEY idx_chaos_audit_event_occurred_at (occurred_at),
    KEY idx_chaos_audit_event_trace_id (trace_id),
    KEY idx_chaos_audit_event_principal_id (principal_id),
    KEY idx_chaos_audit_event_tenant_id (tenant_id),
    KEY idx_audit_tenant_occurred (tenant_id, occurred_at),
    KEY idx_chaos_audit_event_action (action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='chaos 审计事件表';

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

CREATE TABLE IF NOT EXISTS chaos_sequence (
    seq_key VARCHAR(200) NOT NULL COMMENT '计数器 key：bizno:<规则>[:<租户>]:<周期>',
    current_value BIGINT NOT NULL COMMENT '已分配的最大值',
    PRIMARY KEY (seq_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='业务单号号段';
