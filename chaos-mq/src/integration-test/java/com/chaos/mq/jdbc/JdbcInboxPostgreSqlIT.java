package com.chaos.mq.jdbc;

import com.chaos.test.containers.ChaosContainers;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * PostgreSQL 16 上的消费端 Inbox 契约。
 *
 * @author Michael
 * @since 4.4.0
 */
@Testcontainers
class JdbcInboxPostgreSqlIT extends JdbcInboxDatabaseIT {

    @Container
    private static final PostgreSQLContainer POSTGRES = ChaosContainers.postgresql();

    @Override
    protected JdbcDatabaseContainer<?> database() {
        return POSTGRES;
    }

    @Override
    protected String schemaScript() {
        return "db/chaos-mq-inbox-schema-postgresql.sql";
    }
}
