package com.chaos.process;

import com.chaos.process.jdbc.JdbcProcessStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * JDBC 存储上的流程引擎契约测试，使用 H2 与随模块发布的建表脚本。
 *
 * @author Michael
 * @since 1.0.0
 */
class JdbcProcessEngineTest extends ProcessEngineContractTest {

    @Override
    protected ProcessStore newStore() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:process_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-process-schema-h2.sql")).execute(dataSource);
        return new JdbcProcessStore(new JdbcTemplate(dataSource), new ObjectMapper(),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), "chaos_process_");
    }
}
