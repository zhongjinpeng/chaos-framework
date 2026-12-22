package com.chaos.mq.jdbc;

import com.chaos.test.containers.ChaosContainers;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * MySQL 8 上的消费端 Inbox 契约。
 *
 * @author Michael
 * @since 4.4.0
 */
@Testcontainers
class JdbcInboxMySqlIT extends JdbcInboxDatabaseIT {

    @Container
    private static final MySQLContainer MYSQL = ChaosContainers.mysql();

    @Override
    protected JdbcDatabaseContainer<?> database() {
        return MYSQL;
    }

    @Override
    protected String schemaScript() {
        return "db/chaos-mq-inbox-schema-mysql.sql";
    }
}
