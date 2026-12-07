package com.chaos.process;

import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * PostgreSQL 16 上的流程引擎契约。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class JdbcProcessEnginePostgreSqlIT extends JdbcProcessEngineDatabaseIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("postgres:16-alpine")).withDatabaseName("chaos_it");

    @Override
    protected JdbcDatabaseContainer<?> database() {
        return POSTGRES;
    }

    @Override
    protected String schemaScript() {
        return "db/chaos-process-schema-postgresql.sql";
    }
}
