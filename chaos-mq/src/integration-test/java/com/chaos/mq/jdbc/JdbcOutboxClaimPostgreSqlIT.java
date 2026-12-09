package com.chaos.mq.jdbc;

import com.chaos.test.containers.ChaosContainers;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * PostgreSQL 16 上的 outbox SKIP LOCKED 抢占与同键严格顺序契约。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class JdbcOutboxClaimPostgreSqlIT extends JdbcOutboxClaimDatabaseIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = ChaosContainers.postgresql();

    @Override
    protected JdbcDatabaseContainer<?> database() {
        return POSTGRES;
    }

    @Override
    protected String schemaScript() {
        return "db/chaos-mq-outbox-schema-postgresql.sql";
    }

    @Override
    protected boolean autoSelectsSkipLocked() {
        return true;
    }
}
