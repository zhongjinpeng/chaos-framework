create table if not exists chaos_file_task (
    task_id varchar(64) primary key,
    task_type varchar(64) not null,
    tenant_id varchar(128),
    owner_id varchar(128),
    status varchar(16) not null,
    progress int not null,
    file_name varchar(255),
    object_key varchar(512),
    message varchar(500),
    instance_id varchar(128),
    created_at timestamp not null,
    updated_at timestamp not null
);
create index if not exists chaos_file_task_active_ix on chaos_file_task(status, updated_at);
create index if not exists chaos_file_task_owner_ix on chaos_file_task(tenant_id, owner_id, created_at);
