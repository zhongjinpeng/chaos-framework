package com.chaos.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.service.number.JdbcSequenceStore;
import com.chaos.service.task.FileTask;
import com.chaos.service.task.FileTaskStatus;
import com.chaos.service.task.JdbcFileTaskRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * chaos-service 的 JDBC 存储在 MySQL 上的行为：单号号段并发分配、文件任务读写与中断标记。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class ServiceJdbcMySqlIT {

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.4"))
            .withDatabaseName("chaos_it");

    private static DataSource dataSource;

    @BeforeAll
    static void createTables() {
        dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-sequence-schema-mysql.sql"),
                new ClassPathResource("db/chaos-file-task-schema-mysql.sql")).execute(dataSource);
    }

    @Test
    void concurrentNodesShouldAllocateUniqueNumbers() throws Exception {
        TransactionTemplate transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        JdbcSequenceStore nodeA = new JdbcSequenceStore(new JdbcTemplate(dataSource), transactionTemplate,
                "chaos_sequence", 20);
        JdbcSequenceStore nodeB = new JdbcSequenceStore(new JdbcTemplate(dataSource), transactionTemplate,
                "chaos_sequence", 20);
        Set<Long> issued = ConcurrentHashMap.newKeySet();
        ExecutorService executor = Executors.newFixedThreadPool(16);
        for (int i = 0; i < 1000; i++) {
            JdbcSequenceStore store = i % 2 == 0 ? nodeA : nodeB;
            executor.submit(() -> issued.add(store.next("bizno:order:20261205", null)));
        }
        executor.shutdown();
        assertThat(executor.awaitTermination(60, TimeUnit.SECONDS)).isTrue();

        assertThat(issued).hasSize(1000);
    }

    @Test
    void fileTaskRepositoryShouldPersistAndFailStaleTasks() {
        JdbcFileTaskRepository repository = new JdbcFileTaskRepository(new JdbcTemplate(dataSource), "chaos_file_task");
        Instant start = Instant.parse("2026-12-05T00:00:00Z");
        repository.save(new FileTask("task-1", "order-export", "t1", "u1", FileTaskStatus.RUNNING, 30, "订单.xlsx",
                null, null, start, start));

        assertThat(repository.findById("task-1")).hasValueSatisfying(task -> {
            assertThat(task.fileName()).isEqualTo("订单.xlsx");
            assertThat(task.progress()).isEqualTo(30);
        });
        assertThat(repository.failStale(start.plus(Duration.ofMinutes(1)), "中断", start.plus(Duration.ofHours(1))))
                .isEqualTo(1);
        assertThat(repository.findById("task-1").orElseThrow().status()).isEqualTo(FileTaskStatus.FAILED);
    }
}
