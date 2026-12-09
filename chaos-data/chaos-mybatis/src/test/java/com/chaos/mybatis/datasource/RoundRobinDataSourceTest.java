package com.chaos.mybatis.datasource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/**
 * 只读副本轮询数据源健康检查测试。
 */
class RoundRobinDataSourceTest {

    private final Connection replicaConnection = mock(Connection.class);

    private final Connection primaryConnection = mock(Connection.class);

    /**
     * 某个副本获取连接失败时，本次请求改用下一个副本，而不是直接失败；退避期内不再尝试该副本。
     */
    @Test
    void shouldSkipFailingReplicaAndServeFromNextOne() throws SQLException {
        DataSource broken = failing();
        DataSource healthy = healthy(replicaConnection);
        RoundRobinDataSource dataSource = new RoundRobinDataSource(List.of(broken, healthy));

        assertThat(dataSource.getConnection()).isSameAs(replicaConnection);
        assertThat(dataSource.isHealthy(0)).isFalse();
        for (int i = 0; i < 4; i++) {
            assertThat(dataSource.getConnection()).isSameAs(replicaConnection);
        }

        verify(broken, times(1)).getConnection();
        verify(healthy, times(5)).getConnection();
    }

    /**
     * 退避期满后由下一次请求重新探测，探测成功即恢复轮询。
     */
    @Test
    void shouldReprobeReplicaAfterBackoff() throws SQLException {
        MutableClock clock = new MutableClock();
        DataSource flaky = mock(DataSource.class);
        when(flaky.getConnection()).thenThrow(new SQLException("down")).thenReturn(replicaConnection);
        DataSource primary = healthy(primaryConnection);
        RoundRobinDataSource dataSource = new RoundRobinDataSource(List.of(flaky), primary, Duration.ofSeconds(10),
                clock);

        assertThat(dataSource.getConnection()).isSameAs(primaryConnection);
        clock.advance(Duration.ofSeconds(5));
        assertThat(dataSource.getConnection()).isSameAs(primaryConnection);
        verify(flaky, times(1)).getConnection();

        clock.advance(Duration.ofSeconds(6));
        assertThat(dataSource.getConnection()).isSameAs(replicaConnection);
        assertThat(dataSource.isHealthy(0)).isTrue();
    }

    /**
     * 所有副本都不可用：配置了兜底时使用主库，否则抛出最后一次的获取连接异常。
     */
    @Test
    void shouldFallBackToPrimaryOnlyWhenConfigured() throws SQLException {
        RoundRobinDataSource withFallback = new RoundRobinDataSource(List.of(failing(), failing()),
                healthy(primaryConnection), Duration.ofSeconds(30), Clock.systemUTC());
        assertThat(withFallback.getConnection()).isSameAs(primaryConnection);
        assertThat(withFallback.getConnection("u", "p")).isSameAs(primaryConnection);

        RoundRobinDataSource withoutFallback = new RoundRobinDataSource(List.of(failing()));
        assertThatThrownBy(withoutFallback::getConnection).isInstanceOf(SQLException.class).hasMessage("down");
        assertThatThrownBy(withoutFallback::getConnection).isInstanceOf(SQLException.class)
                .hasMessageContaining("no healthy read replica");
    }

    private static DataSource failing() throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("down"));
        return dataSource;
    }

    private static DataSource healthy(Connection connection) throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(dataSource.getConnection("u", "p")).thenReturn(connection);
        return dataSource;
    }

    private static final class MutableClock extends Clock {

        private Instant now = Instant.parse("2026-12-09T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
