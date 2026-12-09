package com.chaos.mq.jdbc;

import com.chaos.test.containers.ChaosContainers;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * MySQL 8 上的 outbox SKIP LOCKED 抢占与同键严格顺序契约。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class JdbcOutboxClaimMySqlIT extends JdbcOutboxClaimDatabaseIT {

    @Container
    private static final MySQLContainer<?> MYSQL = ChaosContainers.mysql();

    @Override
    protected JdbcDatabaseContainer<?> database() {
        return MYSQL;
    }

    @Override
    protected String schemaScript() {
        return "db/chaos-mq-outbox-schema-mysql.sql";
    }

    @Override
    protected boolean autoSelectsSkipLocked() {
        return false;
    }
}
