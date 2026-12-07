package com.chaos.process;

import com.chaos.process.jdbc.JdbcProcessStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.JdbcDatabaseContainer;

/**
 * 在真实数据库上运行流程引擎契约：验证方言相关的 SQL（LIMIT / OFFSET、自增列、唯一索引对 NULL 的处理、布尔列）。
 *
 * @author Michael
 * @since 1.0.0
 */
abstract class JdbcProcessEngineDatabaseIT extends ProcessEngineContractTest {

    private static final String[] TABLES = {"chaos_process_task_candidate", "chaos_process_task",
            "chaos_process_activity", "chaos_process_request", "chaos_process_instance", "chaos_process_definition"};

    /**
     * 返回已启动的数据库容器。
     *
     * @return 容器
     */
    protected abstract JdbcDatabaseContainer<?> database();

    /**
     * 返回方言建表脚本。
     *
     * @return classpath 路径
     */
    protected abstract String schemaScript();

    private static final Set<String> INITIALIZED = ConcurrentHashMap.newKeySet();

    @Override
    protected ProcessStore newStore() {
        JdbcDatabaseContainer<?> container = database();
        DataSource dataSource = new DriverManagerDataSource(container.getJdbcUrl(), container.getUsername(),
                container.getPassword());
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        if (INITIALIZED.add(container.getJdbcUrl())) {
            new ResourceDatabasePopulator(new ClassPathResource(schemaScript())).execute(dataSource);
        }
        // 每个场景从空表开始：契约中的待办查询断言依赖数据隔离。
        for (String table : TABLES) {
            jdbcTemplate.update("delete from " + table);
        }
        return new JdbcProcessStore(jdbcTemplate, new ObjectMapper(),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), "chaos_process_");
    }
}
