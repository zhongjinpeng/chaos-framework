package com.chaos.process.saga;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.process.jdbc.JdbcSagaStateRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * MySQL 上的 Saga 崩溃恢复：两个“实例”同时恢复同一个实例时只有一个执行补偿。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class JdbcSagaRecoveryMySqlIT {

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.4"))
            .withDatabaseName("chaos_it");

    private static final Instant START = Instant.parse("2026-12-05T00:00:00Z");

    @Test
    void onlyOneNodeShouldCompensateACrashedSaga() {
        DataSource dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-process-schema-mysql.sql")).execute(dataSource);
        JdbcSagaStateRepository repository = new JdbcSagaStateRepository(new JdbcTemplate(dataSource));
        List<String> compensated = new ArrayList<>();
        SagaStep<String> reserve = new SagaStep<>() {
            @Override
            public String name() {
                return "reserve";
            }

            @Override
            public void execute(String context) {
            }

            @Override
            public void compensate(String context) {
                compensated.add(context);
            }
        };
        SagaDefinition<String> definition = new SagaDefinition<>("checkout", List.of(reserve), c -> c, d -> d);
        repository.insert(new SagaInstance("saga-mysql-1", "checkout", "", "", "",
                SagaStatus.RUNNING, List.of(), List.of(), "order-1", null, 0, 1L, START, START));
        Clock later = Clock.fixed(START.plus(Duration.ofMinutes(10)), ZoneOffset.UTC);
        SagaCoordinator nodeA = new SagaCoordinator(null, repository, List.of(definition), later, Duration.ofMinutes(5), 3, 10);
        SagaCoordinator nodeB = new SagaCoordinator(null, repository, List.of(definition), later, Duration.ofMinutes(5), 3, 10);

        int handled = nodeA.recover() + nodeB.recover();

        assertThat(handled).isEqualTo(1);
        assertThat(compensated).containsExactly("order-1");
        assertThat(repository.findById("saga-mysql-1").orElseThrow().status()).isEqualTo(SagaStatus.COMPENSATED);
    }
}
