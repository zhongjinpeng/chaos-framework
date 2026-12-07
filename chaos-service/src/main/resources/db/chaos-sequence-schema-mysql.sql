-- Chaos 业务单号号段表（MySQL 8.0+）
CREATE TABLE IF NOT EXISTS chaos_sequence (
    seq_key VARCHAR(200) NOT NULL COMMENT '计数器 key：bizno:<规则>[:<租户>]:<周期>',
    current_value BIGINT NOT NULL COMMENT '已分配的最大值',
    PRIMARY KEY (seq_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='业务单号号段';
