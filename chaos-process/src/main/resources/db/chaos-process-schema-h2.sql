-- Chaos 流程引擎 H2 建表脚本（开发与测试）
create table if not exists chaos_process_definition (tenant_id varchar(128) not null, process_code varchar(128) not null, definition_version int not null, definition_json clob not null, primary key (tenant_id, process_code, definition_version));
create table if not exists chaos_process_instance (instance_id varchar(64) primary key, tenant_id varchar(128) not null, process_code varchar(128) not null, definition_version int not null, business_type varchar(128) not null, business_id varchar(128) not null, status varchar(16) not null, running_marker varchar(16), started_by varchar(128), started_at timestamp not null, ended_at timestamp, version bigint not null, instance_json clob not null);
create unique index if not exists chaos_process_active_uq on chaos_process_instance(tenant_id, process_code, business_type, business_id, running_marker);
create index if not exists chaos_process_started_ix on chaos_process_instance(tenant_id, started_by, started_at);
create index if not exists idx_process_instance_status_ended on chaos_process_instance(status, ended_at);
create table if not exists chaos_process_task (task_id varchar(64) primary key, instance_id varchar(64) not null, tenant_id varchar(128) not null, node_key varchar(128) not null, group_id varchar(64), status varchar(16) not null, assignee_id varchar(128), claim_expires_at timestamp, due_at timestamp, overdue boolean not null, created_at timestamp not null, completed_at timestamp, version bigint not null, task_json clob not null);
create index if not exists chaos_process_task_instance_ix on chaos_process_task(instance_id, status);
create index if not exists chaos_process_task_assignee_ix on chaos_process_task(tenant_id, assignee_id, status);
create index if not exists chaos_process_task_group_ix on chaos_process_task(group_id);
create index if not exists chaos_process_task_due_ix on chaos_process_task(status, overdue, due_at);
create table if not exists chaos_process_task_candidate (task_id varchar(64) not null, tenant_id varchar(128) not null, candidate_type char(1) not null, candidate_id varchar(128) not null, primary key (task_id, candidate_type, candidate_id));
create index if not exists chaos_process_candidate_ix on chaos_process_task_candidate(tenant_id, candidate_type, candidate_id);
create table if not exists chaos_process_activity (seq bigint auto_increment, activity_id varchar(64) primary key, instance_id varchar(64) not null, tenant_id varchar(128) not null, task_id varchar(64), node_key varchar(128), activity_type varchar(32) not null, operator_id varchar(128), event_name varchar(128), target_user_id varchar(128), comment_text varchar(1000), occurred_at timestamp not null);
create index if not exists chaos_process_activity_ix on chaos_process_activity(instance_id, occurred_at);
create table if not exists chaos_process_request (tenant_id varchar(128) not null, request_id varchar(128) not null, request_type varchar(16) not null, entity_id varchar(64) not null, fingerprint clob not null, primary key (tenant_id, request_id));
create index if not exists idx_process_request_type_entity on chaos_process_request(request_type, entity_id);
create table if not exists chaos_saga_instance (saga_id varchar(64) primary key, saga_name varchar(128) not null, tenant_id varchar(128) not null default '', user_id varchar(128) not null default '', trace_id varchar(128) not null default '', status varchar(32) not null, completed_steps varchar(2000) not null, compensated_steps varchar(2000) not null, context_data clob, last_error varchar(1024), attempts integer not null, version bigint not null, created_at timestamp not null, updated_at timestamp not null);
create index if not exists chaos_saga_recoverable_ix on chaos_saga_instance(status, updated_at);
