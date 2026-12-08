package com.chaos.service.number;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link JdbcSequenceStore} 测试：两个实例共享一张表并发取号，不能重复。
 *
 * @author Michael
 * @since 1.0.0
 */
class JdbcSequenceStoreTest {

    @Test
    void storesSharingATableShouldNeverHandOutDuplicates() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:sequence_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-sequence-schema-h2.sql")).execute(dataSource);
        TransactionTemplate transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        JdbcSequenceStore nodeA = new JdbcSequenceStore(new JdbcTemplate(dataSource), transactionTemplate,
                "chaos_sequence", 10);
        JdbcSequenceStore nodeB = new JdbcSequenceStore(new JdbcTemplate(dataSource), transactionTemplate,
                "chaos_sequence", 10);
        Set<Long> issued = ConcurrentHashMap.newKeySet();
        ExecutorService executor = Executors.newFixedThreadPool(8);
        for (int i = 0; i < 400; i++) {
            JdbcSequenceStore store = i % 2 == 0 ? nodeA : nodeB;
            executor.submit(() -> issued.add(store.next("bizno:order:20261205", null)));
        }
        executor.shutdown();
        assertThat(executor.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

        assertThat(issued).hasSize(400);
        assertThat(nodeA.next("bizno:other:all", null)).isEqualTo(1);
    }

    @Test
    void shouldSupportSchemaQualifiedTableAndPurgeExpiredHistoricalPeriods() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:sequence_cleanup_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        ResourceDatabasePopulator populator =
                new ResourceDatabasePopulator(new ClassPathResource("db/chaos-sequence-schema-h2.sql"));
        populator.execute(dataSource);
        // 验证 IF NOT EXISTS 重复执行不报错
        populator.execute(dataSource);

        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("create schema if not exists biz_num");
        jdbcTemplate.execute("create table if not exists biz_num.chaos_sequence "
                + "(seq_key varchar(200) primary key, current_value bigint not null)");

        TransactionTemplate txTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        assertThatThrownBy(() -> new JdbcSequenceStore(jdbcTemplate, txTemplate, "bad;table", 5))
                .isInstanceOf(IllegalArgumentException.class);

        JdbcSequenceStore store = new JdbcSequenceStore(jdbcTemplate, txTemplate, "biz_num.chaos_sequence", 5);
        assertThat(store.next("bizno:order:20261201", null)).isEqualTo(1);
        assertThat(store.next("bizno:order:tenantA:20261204", null)).isEqualTo(1);
        assertThat(store.next("bizno:order:20261206", null)).isEqualTo(1);
        assertThat(store.next("bizno:invoice:202611", null)).isEqualTo(1);
        assertThat(store.next("bizno:invoice:202612", null)).isEqualTo(1);
        assertThat(store.next("bizno:contract:2025", null)).isEqualTo(1);
        assertThat(store.next("bizno:perm:all", null)).isEqualTo(1);

        // 按规则定向清理 20261205 之前的日周期（含多租户 key）
        int ruleDeleted = store.deleteKeysBeforePeriod("order", "20261205", 10);
        assertThat(ruleDeleted).isEqualTo(2);

        // 全局按截止日期 2026-12-06 清理历史月周期（202611）与年周期（2025），保留当前周期与 all
        int purged = store.purgeExpiredPeriods(LocalDate.of(2026, 12, 6), 10);
        assertThat(purged).isEqualTo(2);

        Long remaining = jdbcTemplate.queryForObject(
                "select count(*) from biz_num.chaos_sequence", Long.class);
        assertThat(remaining).isEqualTo(3L);
        // 被清理的旧周期如果重新分配，内存缓存已被驱逐，应从 1 重新开始
        assertThat(store.next("bizno:order:20261201", null)).isEqualTo(1);
        // 未过期的周期继续递增
        assertThat(store.next("bizno:perm:all", null)).isEqualTo(2);
    }

    /**
     * 新周期首次分配时两个实例可能在 MySQL 上互相死锁，被回滚的一方必须重试而不是让取号失败。
     */
    @Test
    void shouldRetryWhenFirstAllocationIsDeadlockVictim() {
        JdbcOperations jdbc = mock(JdbcOperations.class);
        when(jdbc.update(startsWith("update"), any(Object[].class))).thenReturn(0, 1);
        when(jdbc.update(startsWith("insert"), any(Object[].class)))
                .thenThrow(new CannotAcquireLockException("Deadlock found when trying to get lock"));
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(40L);
        TransactionTemplate transactions = new TransactionTemplate(mock(PlatformTransactionManager.class));

        assertThat(new JdbcSequenceStore(jdbc, transactions, "chaos_sequence", 20).next("bizno:order:1", null))
                .isEqualTo(21L);

        when(jdbc.update(startsWith("update"), any(Object[].class)))
                .thenThrow(new CannotAcquireLockException("still locked"));
        assertThatThrownBy(() -> new JdbcSequenceStore(jdbc, transactions, "chaos_sequence", 20)
                .next("bizno:order:2", null))
                .isInstanceOf(IllegalStateException.class).hasCauseInstanceOf(CannotAcquireLockException.class);
    }
}
