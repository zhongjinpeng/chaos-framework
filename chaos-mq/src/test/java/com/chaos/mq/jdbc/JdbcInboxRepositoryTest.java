package com.chaos.mq.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.core.sql.DatabaseType;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 数据库识别失败后的行为。
 *
 * @author Michael
 * @since 4.4.0
 */
class JdbcInboxRepositoryTest {

    @AfterEach
    void tearDown() {
        TransactionSynchronizationManager.clear();
    }

    /**
     * 第一次识别时数据库不可用，不能永久按“不是 PostgreSQL”处理；识别成功后不再重复查询。
     */
    @Test
    void failedDetectionShouldNotBeCached() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        JdbcOperations jdbc = mock(JdbcOperations.class);
        when(jdbc.execute(any(ConnectionCallback.class)))
                .thenThrow(new DataAccessResourceFailureException("down")).thenReturn(DatabaseType.POSTGRESQL);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        JdbcInboxRepository repository = new JdbcInboxRepository(jdbc, null);

        for (int i = 0; i < 3; i++) {
            repository.register("g", "t", "m" + i, Instant.EPOCH);
        }

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(3)).update(sql.capture(), any(Object[].class));
        assertThat(sql.getAllValues()).extracting(value -> value.contains("on conflict"))
                .isEqualTo(List.of(false, true, true));
        verify(jdbc, times(2)).execute(any(ConnectionCallback.class));
    }
}
