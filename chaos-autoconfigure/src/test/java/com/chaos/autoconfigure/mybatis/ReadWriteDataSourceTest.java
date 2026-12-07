package com.chaos.autoconfigure.mybatis;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.mybatis.config.ChaosMybatisProperties;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 读写分离测试：只读事务走副本，普通事务与无事务访问走主库。
 *
 * @author Michael
 * @since 1.0.0
 */
class ReadWriteDataSourceTest {

    @Test
    void readOnlyTransactionsShouldUseReplica() throws Exception {
        String primaryUrl = database("primary");
        String replicaUrl = database("replica");
        ChaosMybatisProperties.Replica replica = new ChaosMybatisProperties.Replica();
        replica.setUrl(replicaUrl);
        replica.setUsername("sa");
        replica.setPassword("");
        ChaosMybatisProperties.ReadWrite readWrite = new ChaosMybatisProperties.ReadWrite();
        readWrite.setEnabled(true);
        readWrite.setReplicas(List.of(replica));
        ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor postProcessor =
                new ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor(readWrite);

        DataSource dataSource = (DataSource) postProcessor.postProcessAfterInitialization(
                new DriverManagerDataSource(primaryUrl, "sa", ""), "dataSource");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        TransactionTemplate readOnly = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        readOnly.setReadOnly(true);
        TransactionTemplate readWriteTx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));

        try {
            String inReadOnlyTransaction = readOnly.execute(
                    status -> jdbcTemplate.queryForObject("select name from marker", String.class));
            String inReadWriteTransaction = readWriteTx.execute(
                    status -> jdbcTemplate.queryForObject("select name from marker", String.class));
            assertThat(inReadOnlyTransaction).isEqualTo("replica");
            assertThat(inReadWriteTransaction).isEqualTo("primary");
            assertThat(jdbcTemplate.queryForObject("select name from marker", String.class)).isEqualTo("primary");
        } finally {
            postProcessor.destroy();
        }
    }

    @Test
    void otherDataSourceBeansShouldNotBeWrapped() {
        ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor postProcessor =
                new ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor(
                        new ChaosMybatisProperties.ReadWrite());
        DriverManagerDataSource reporting = new DriverManagerDataSource(database("reporting"), "sa", "");

        assertThat(postProcessor.postProcessAfterInitialization(reporting, "reportingDataSource")).isSameAs(reporting);
    }

    private static String database(String name) {
        String url = "jdbc:h2:mem:" + name + "_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        JdbcTemplate jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        jdbcTemplate.execute("create table marker (name varchar(16))");
        jdbcTemplate.update("insert into marker values (?)", name);
        return url;
    }
}
