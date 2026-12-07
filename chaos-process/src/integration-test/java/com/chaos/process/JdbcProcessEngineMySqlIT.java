package com.chaos.process;

import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * MySQL 8.4 上的流程引擎契约。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class JdbcProcessEngineMySqlIT extends JdbcProcessEngineDatabaseIT {

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.4"))
            .withDatabaseName("chaos_it");

    @Override
    protected JdbcDatabaseContainer<?> database() {
        return MYSQL;
    }

    @Override
    protected String schemaScript() {
        return "db/chaos-process-schema-mysql.sql";
    }
}
