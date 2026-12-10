-- Chaos 流程引擎 PostgreSQL 建表脚本
CREATE TABLE IF NOT EXISTS chaos_process_definition (
    tenant_id VARCHAR(128) NOT NULL,
    process_code VARCHAR(128) NOT NULL,
    definition_version INTEGER NOT NULL,
    definition_json TEXT NOT NULL,
    PRIMARY KEY (tenant_id, process_code, definition_version)
);

CREATE TABLE IF NOT EXISTS chaos_process_instance (
    instance_id VARCHAR(64) PRIMARY KEY,
    tenant_id VARCHAR(128) NOT NULL,
    process_code VARCHAR(128) NOT NULL,
    definition_version INTEGER NOT NULL,
    business_type VARCHAR(128) NOT NULL,
    business_id VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL,
    running_marker VARCHAR(16),
    started_by VARCHAR(128),
    started_at TIMESTAMPTZ NOT NULL,
    ended_at TIMESTAMPTZ,
    version BIGINT NOT NULL,
    instance_json TEXT NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS chaos_process_active_uq
    ON chaos_process_instance (tenant_id, process_code, business_type, business_id, running_marker);
CREATE INDEX IF NOT EXISTS chaos_process_started_ix ON chaos_process_instance (tenant_id, started_by, started_at);
CREATE INDEX IF NOT EXISTS idx_process_instance_status_ended ON chaos_process_instance (status, ended_at);

CREATE TABLE IF NOT EXISTS chaos_process_task (
    task_id VARCHAR(64) PRIMARY KEY,
    instance_id VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(128) NOT NULL,
    node_key VARCHAR(128) NOT NULL,
    group_id VARCHAR(64),
    status VARCHAR(16) NOT NULL,
    assignee_id VARCHAR(128),
    claim_expires_at TIMESTAMPTZ,
    due_at TIMESTAMPTZ,
    overdue BOOLEAN NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    version BIGINT NOT NULL,
    task_json TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS chaos_process_task_instance_ix ON chaos_process_task (instance_id, status);
CREATE INDEX IF NOT EXISTS chaos_process_task_assignee_ix ON chaos_process_task (tenant_id, assignee_id, status);
CREATE INDEX IF NOT EXISTS chaos_process_task_tenant_status_ix ON chaos_process_task (tenant_id, status, created_at);
CREATE INDEX IF NOT EXISTS chaos_process_task_group_ix ON chaos_process_task (group_id);
CREATE INDEX IF NOT EXISTS chaos_process_task_due_ix ON chaos_process_task (status, overdue, due_at);

CREATE TABLE IF NOT EXISTS chaos_process_task_candidate (
    task_id VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(128) NOT NULL,
    candidate_type CHAR(1) NOT NULL,
    candidate_id VARCHAR(128) NOT NULL,
    PRIMARY KEY (task_id, candidate_type, candidate_id)
);

CREATE INDEX IF NOT EXISTS chaos_process_candidate_ix ON chaos_process_task_candidate (tenant_id, candidate_type, candidate_id);

CREATE TABLE IF NOT EXISTS chaos_process_activity (
    seq BIGSERIAL,
    activity_id VARCHAR(64) PRIMARY KEY,
    instance_id VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(128) NOT NULL,
    task_id VARCHAR(64),
    node_key VARCHAR(128),
    activity_type VARCHAR(32) NOT NULL,
    operator_id VARCHAR(128),
    event_name VARCHAR(128),
    target_user_id VARCHAR(128),
    comment_text VARCHAR(1000),
    occurred_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS chaos_process_activity_ix ON chaos_process_activity (instance_id, occurred_at);

CREATE TABLE IF NOT EXISTS chaos_process_request (
    tenant_id VARCHAR(128) NOT NULL,
    request_id VARCHAR(128) NOT NULL,
    request_type VARCHAR(16) NOT NULL,
    entity_id VARCHAR(64) NOT NULL,
    fingerprint TEXT NOT NULL,
    PRIMARY KEY (tenant_id, request_id)
);

CREATE INDEX IF NOT EXISTS idx_process_request_type_entity ON chaos_process_request (request_type, entity_id);

CREATE TABLE IF NOT EXISTS chaos_saga_instance (
    saga_id VARCHAR(64) PRIMARY KEY,
    saga_name VARCHAR(128) NOT NULL,
    tenant_id VARCHAR(128) NOT NULL DEFAULT '',
    user_id VARCHAR(128) NOT NULL DEFAULT '',
    trace_id VARCHAR(128) NOT NULL DEFAULT '',
    status VARCHAR(32) NOT NULL,
    completed_steps VARCHAR(2000) NOT NULL,
    compensated_steps VARCHAR(2000) NOT NULL,
    context_data TEXT,
    last_error VARCHAR(1024),
    attempts INTEGER NOT NULL,
    version BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS chaos_saga_recoverable_ix
    ON chaos_saga_instance (status, updated_at);
