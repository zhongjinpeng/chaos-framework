package com.chaos.mybatis.datasource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.sql.Connection;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.AbstractDataSource;

/**
 * 动态租户数据源的空闲淘汰。
 */
class TenantDataSourceIdleEvictionTest {

    @AfterEach
    void clearRoute() {
        DataSourceContextHolder.clear();
    }

    /**
     * 空闲的租户数据源被移出缓存，下一轮才关闭；再次访问时重新创建。未超时或传入零时长时不淘汰。
     */
    @Test
    void shouldEvictIdleTenantDataSourceAndCloseItOnNextSweep() throws Exception {
        AtomicInteger created = new AtomicInteger();
        CloseableDataSource[] latest = new CloseableDataSource[1];
        TenantDataSourceProvider provider = tenantId -> {
            created.incrementAndGet();
            latest[0] = new CloseableDataSource();
            return Optional.of(latest[0]);
        };
        try (ChaosDynamicRoutingDataSource routing = new ChaosDynamicRoutingDataSource(
                "primary", new CloseableDataSource(), Map.of(), provider)) {
            try (var ignored = DataSourceContextHolder.push("tenant:acme")) {
                routing.getConnection();
            }
            CloseableDataSource first = latest[0];

            assertThat(routing.evictIdleTenantDataSources(Duration.ZERO)).isZero();
            assertThat(routing.evictIdleTenantDataSources(Duration.ofHours(1))).isZero();
            assertThat(routing.cachedTenantIds()).containsExactly("acme");

            assertThat(routing.evictIdleTenantDataSources(Duration.ofNanos(1))).isEqualTo(1);
            assertThat(routing.cachedTenantIds()).isEmpty();
            assertThat(first.closed).isFalse();

            assertThat(routing.evictIdleTenantDataSources(Duration.ofHours(1))).isZero();
            assertThat(first.closed).isTrue();

            try (var ignored = DataSourceContextHolder.push("tenant:acme")) {
                routing.getConnection();
            }
            assertThat(created.get()).isEqualTo(2);
            assertThat(latest[0]).isNotSameAs(first);
            assertThat(latest[0].closed).isFalse();
        }
        assertThat(latest[0].closed).isTrue();
    }

    private static final class CloseableDataSource extends AbstractDataSource implements AutoCloseable {

        private volatile boolean closed;

        @Override
        public Connection getConnection() {
            return mock(Connection.class);
        }

        @Override
        public Connection getConnection(String username, String password) {
            return getConnection();
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
