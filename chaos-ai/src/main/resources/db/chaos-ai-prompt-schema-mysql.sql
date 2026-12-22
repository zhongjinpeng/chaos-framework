-- chaos-ai 提示词版本与发布状态（MySQL 8.0+）。版本内容不可修改，改动请新增版本。
create table if not exists chaos_ai_prompt (
    name varchar(64) not null,
    version varchar(64) not null,
    content mediumtext not null,
    created_by varchar(64),
    created_at datetime(3) not null,
    primary key (name, version)
) engine = InnoDB default charset = utf8mb4 collate utf8mb4_bin;

create table if not exists chaos_ai_prompt_release (
    name varchar(64) not null primary key,
    active_version varchar(64) not null,
    candidate_version varchar(64),
    candidate_percent integer not null default 0,
    updated_by varchar(64),
    updated_at datetime(3) not null
) engine = InnoDB default charset = utf8mb4 collate utf8mb4_bin;
