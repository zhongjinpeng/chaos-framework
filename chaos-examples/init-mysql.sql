-- Chaos 示例工程本地 Docker Compose 数据库初始化脚本（首次启动自动创建 order / mall / crm 三个独立库）
CREATE DATABASE IF NOT EXISTS chaos_order CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS chaos_mall CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE DATABASE IF NOT EXISTS chaos_crm CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
