package com.chaos.autoconfigure.mybatis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.mybatis.config.ChaosMybatisProperties;
import com.chaos.mybatis.datasource.RoundRobinDataSource;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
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

    /**
     * 副本不可用时只读事务默认回退主库，而不是让请求失败；关闭回退后抛出获取连接异常。
     */
    @Test
    void readOnlyTransactionsShouldFallBackToPrimaryWhenReplicaIsDown() throws Exception {
        String primaryUrl = database("primary_fallback");
        ChaosMybatisProperties.Replica replica = new ChaosMybatisProperties.Replica();
        replica.setUrl("jdbc:h2:mem:missing_" + UUID.randomUUID() + ";IFEXISTS=TRUE");
        replica.setUsername("sa");
        replica.setPassword("");
        replica.setConnectionTimeout(Duration.ofMillis(250));
        ChaosMybatisProperties.ReadWrite readWrite = new ChaosMybatisProperties.ReadWrite();
        readWrite.setEnabled(true);
        readWrite.setReplicas(List.of(replica));

        ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor fallback =
                new ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor(readWrite);
        try {
            DataSource dataSource = (DataSource) fallback.postProcessAfterInitialization(
                    new DriverManagerDataSource(primaryUrl, "sa", ""), "dataSource");
            assertThat(readOnlyQuery(dataSource)).isEqualTo("primary_fallback");
            assertThat(readOnlyQuery(dataSource)).isEqualTo("primary_fallback");
        } finally {
            fallback.destroy();
        }

        readWrite.setFallbackToPrimary(false);
        ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor strict =
                new ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor(readWrite);
        try {
            DataSource dataSource = (DataSource) strict.postProcessAfterInitialization(
                    new DriverManagerDataSource(primaryUrl, "sa", ""), "dataSource");
            assertThatThrownBy(() -> readOnlyQuery(dataSource)).isInstanceOf(DataAccessException.class);
        } finally {
            strict.destroy();
        }
    }

    private static String readOnlyQuery(DataSource dataSource) {
        TransactionTemplate readOnly = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        readOnly.setReadOnly(true);
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        return readOnly.execute(status -> jdbcTemplate.queryForObject("select name from marker", String.class));
    }

    @Test
    void otherDataSourceBeansShouldNotBeWrapped() {
        ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor postProcessor =
                new ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor(
                        new ChaosMybatisProperties.ReadWrite());
        DriverManagerDataSource reporting = new DriverManagerDataSource(database("reporting"), "sa", "");

        assertThat(postProcessor.postProcessAfterInitialization(reporting, "reportingDataSource")).isSameAs(reporting);
    }

    @Test
    void multipleReplicasShouldHaveDistinctIndexedPoolNames() throws Exception {
        ChaosMybatisProperties.Replica r0 = new ChaosMybatisProperties.Replica();
        r0.setUrl(database("replica0"));
        r0.setUsername("sa");
        r0.setPassword("");
        ChaosMybatisProperties.Replica r1 = new ChaosMybatisProperties.Replica();
        r1.setUrl(database("replica1"));
        r1.setUsername("sa");
        r1.setPassword("");
        ChaosMybatisProperties.ReadWrite readWrite = new ChaosMybatisProperties.ReadWrite();
        readWrite.setEnabled(true);
        readWrite.setReplicas(List.of(r0, r1));
        ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor postProcessor =
                new ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor(readWrite);

        try {
            LazyConnectionDataSourceProxy proxy = (LazyConnectionDataSourceProxy) postProcessor
                    .postProcessAfterInitialization(new DriverManagerDataSource(database("primary_multi"), "sa", ""),
                            "dataSource");
            Field replicasField = ChaosMybatisAutoConfiguration.ReadWriteDataSourcePostProcessor.class
                    .getDeclaredField("replicas");
            replicasField.setAccessible(true);
            List<DataSource> targets = ((RoundRobinDataSource) replicasField.get(postProcessor)).dataSources();

            assertThat(proxy).isNotNull();
            assertThat(targets).hasSize(2)
                    .allMatch(HikariDataSource.class::isInstance)
                    .extracting(ds -> ((HikariDataSource) ds).getPoolName())
                    .containsExactly("chaos-replica-0", "chaos-replica-1");
        } finally {
            postProcessor.destroy();
        }
    }

    private static String database(String name) {
        String url = "jdbc:h2:mem:" + name + "_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        JdbcTemplate jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        jdbcTemplate.execute("create table marker (name varchar(16))");
        jdbcTemplate.update("insert into marker values (?)", name);
        return url;
    }
}
