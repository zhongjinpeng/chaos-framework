-- chaos-mq inbox 表（MySQL 8.0+ / MariaDB 10.5+）：消费去重记录，必须与业务表在同一个库。
-- message_id、consumer_group 使用区分大小写的排序规则，避免仅大小写不同的消息被误判为重复。
create table if not exists chaos_mq_inbox (
    id bigint not null auto_increment primary key,
    consumer_group varchar(128) character set utf8mb4 collate utf8mb4_bin not null,
    topic varchar(255) character set utf8mb4 collate utf8mb4_bin not null,
    message_id varchar(128) character set utf8mb4 collate utf8mb4_bin not null,
    processed_at datetime(3) not null,
    unique key uk_chaos_mq_inbox_message (consumer_group, topic, message_id),
    key idx_chaos_mq_inbox_processed (processed_at)
) engine = InnoDB default charset = utf8mb4;
