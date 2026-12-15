package com.chaos.mq.jdbc;

import java.util.Locale;

/**
 * JDBC outbox 抢占到期消息的方式。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum OutboxClaimStrategy {

    /**
     * 自动选择：存在管理 outbox 数据源的事务管理器且数据库为 PostgreSQL 9.5+ 时使用 {@link #SKIP_LOCKED}，
     * 否则使用 {@link #CONDITIONAL_UPDATE}。
     *
     * <p>MySQL / MariaDB 即使支持 SKIP LOCKED 也不会自动选择：抢占查询同时匹配 PENDING/RETRYING 与超时的
     * SENDING 并按 {@code next_retry_at, created_at} 排序，无法按索引顺序读取，InnoDB 会在 filesort 前锁住所有
     * 匹配行（REPEATABLE READ 下还有 next-key 锁）直到事务提交，阻塞其他实例、结果回写和业务插入。</p>
     */
    AUTO,

    /**
     * 在一个短事务内 {@code SELECT ... FOR UPDATE SKIP LOCKED} 锁定候选行再更新为 SENDING，
     * 多实例并发时各自拿到不同的行，不会因为竞争同一批候选而空转。需要事务管理器。
     *
     * <p>在 MySQL / MariaDB 上显式选择时需自行评估锁范围（见 {@link #AUTO}），积压较多时可能锁住大量行。</p>
     */
    SKIP_LOCKED,

    /**
     * 先无锁查询候选（limit 的 3 倍），再按状态条件逐条 UPDATE，竞争失败的行跳过。所有数据库都支持。
     */
    CONDITIONAL_UPDATE;

    /**
     * 按数据库产品与版本判断是否支持 {@code FOR UPDATE SKIP LOCKED}。
     *
     * @param databaseProduct {@code DatabaseMetaData#getDatabaseProductName()}
     * @param majorVersion 主版本号
     * @param minorVersion 次版本号
     * @return 支持时为 {@code true}
     */
    public static boolean supportsSkipLocked(String databaseProduct, int majorVersion, int minorVersion) {
        String product = databaseProduct == null ? "" : databaseProduct.toLowerCase(Locale.ROOT);
        if (product.contains("mariadb")) {
            return majorVersion > 10 || (majorVersion == 10 && minorVersion >= 6);
        }
        if (product.contains("mysql")) {
            return majorVersion >= 8;
        }
        if (product.contains("postgres")) {
            return majorVersion > 9 || (majorVersion == 9 && minorVersion >= 5);
        }
        return false;
    }

    /**
     * 判断 {@link #AUTO} 模式下是否选择 {@code FOR UPDATE SKIP LOCKED}：只在 PostgreSQL 9.5+ 上选择。
     *
     * @param databaseProduct {@code DatabaseMetaData#getDatabaseProductName()}
     * @param majorVersion 主版本号
     * @param minorVersion 次版本号
     * @return 自动选择 SKIP LOCKED 时为 {@code true}
     */
    public static boolean autoSelectsSkipLocked(String databaseProduct, int majorVersion, int minorVersion) {
        String product = databaseProduct == null ? "" : databaseProduct.toLowerCase(Locale.ROOT);
        return product.contains("postgres") && supportsSkipLocked(databaseProduct, majorVersion, minorVersion);
    }
}
