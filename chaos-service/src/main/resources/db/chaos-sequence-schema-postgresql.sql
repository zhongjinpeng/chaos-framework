-- Chaos 业务单号号段表（PostgreSQL）
CREATE TABLE IF NOT EXISTS chaos_sequence (
    seq_key VARCHAR(200) PRIMARY KEY,
    current_value BIGINT NOT NULL
);
