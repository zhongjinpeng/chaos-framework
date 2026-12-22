-- chaos-ai 提示词版本与发布状态（PostgreSQL 12+）。版本内容不可修改，改动请新增版本。
create table if not exists chaos_ai_prompt (
    name varchar(64) not null,
    version varchar(64) not null,
    content text not null,
    created_by varchar(64),
    created_at timestamptz not null,
    primary key (name, version)
);

create table if not exists chaos_ai_prompt_release (
    name varchar(64) not null primary key,
    active_version varchar(64) not null,
    candidate_version varchar(64),
    candidate_percent integer not null default 0,
    updated_by varchar(64),
    updated_at timestamptz not null
);
