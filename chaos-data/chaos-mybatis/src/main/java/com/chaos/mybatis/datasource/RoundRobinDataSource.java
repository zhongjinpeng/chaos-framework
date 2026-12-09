package com.chaos.mybatis.datasource;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.AbstractDataSource;

/**
 * 按轮询从多个只读副本获取连接的数据源，作为读写分离中的只读数据源。
 *
 * <p>轻量健康检查：从某个副本获取连接失败时，把它标记为不健康并在 {@code unhealthyBackoff} 内跳过，
 * 本次请求继续尝试下一个副本；退避期满后由下一次请求顺带重新探测（获取连接成功即恢复）。
 * 所有副本都不可用时，配置了兜底数据源（通常是主库）则改从兜底数据源获取连接，否则抛出最后一次的异常。</p>
 *
 * <p>只覆盖获取连接阶段的失败；连接建立后执行 SQL 时断开、主从复制延迟不在检查范围内。
 * 退避期满后的探测会占用一次请求的连接超时时间，副本连接池应配置较短的 {@code connection-timeout}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RoundRobinDataSource extends AbstractDataSource implements AutoCloseable {

    /**
     * 默认不健康退避时长。
     */
    public static final Duration DEFAULT_UNHEALTHY_BACKOFF = Duration.ofSeconds(30);

    private static final Logger log = LoggerFactory.getLogger(RoundRobinDataSource.class);

    private final List<DataSource> dataSources;

    private final DataSource fallback;

    private final long backoffMillis;

    private final Clock clock;

    private final AtomicInteger next = new AtomicInteger();

    /**
     * 每个副本的不健康截止时间（毫秒时间戳），0 表示健康。
     */
    private final AtomicLongArray unhealthyUntil;

    /**
     * 创建轮询数据源：不配置兜底数据源，所有副本都不可用时抛出异常。
     *
     * @param dataSources 只读副本，至少一个
     */
    public RoundRobinDataSource(List<DataSource> dataSources) {
        this(dataSources, null, DEFAULT_UNHEALTHY_BACKOFF, Clock.systemUTC());
    }

    /**
     * 创建带健康检查与兜底的轮询数据源。
     *
     * @param dataSources 只读副本，至少一个
     * @param fallback 所有副本都不可用时的兜底数据源（通常是主库），为 {@code null} 时不兜底
     * @param unhealthyBackoff 副本获取连接失败后被跳过的时长，为 {@code null} 或非正数时使用默认值
     * @param clock 时钟
     */
    public RoundRobinDataSource(List<DataSource> dataSources, DataSource fallback, Duration unhealthyBackoff,
                                Clock clock) {
        Objects.requireNonNull(dataSources, "dataSources must not be null");
        if (dataSources.isEmpty()) {
            throw new IllegalArgumentException("at least one replica data source is required");
        }
        this.dataSources = List.copyOf(dataSources);
        this.fallback = fallback;
        Duration backoff = unhealthyBackoff == null || unhealthyBackoff.isNegative() || unhealthyBackoff.isZero()
                ? DEFAULT_UNHEALTHY_BACKOFF
                : unhealthyBackoff;
        this.backoffMillis = backoff.toMillis();
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.unhealthyUntil = new AtomicLongArray(this.dataSources.size());
    }

    @Override
    public Connection getConnection() throws SQLException {
        return acquire(null, null, false);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return acquire(username, password, true);
    }

    /**
     * 返回副本列表。
     *
     * @return 副本数据源
     */
    public List<DataSource> dataSources() {
        return dataSources;
    }

    /**
     * 副本当前是否被视为健康（不在退避期内）。
     *
     * @param index 副本下标
     * @return 健康时为 {@code true}
     */
    public boolean isHealthy(int index) {
        return unhealthyUntil.get(index) <= clock.millis();
    }

    /**
     * 关闭实现了 {@link AutoCloseable} 的副本连接池；兜底数据源由其所有者负责关闭。
     *
     * @throws Exception 关闭失败
     */
    @Override
    public void close() throws Exception {
        for (DataSource dataSource : dataSources) {
            if (dataSource instanceof AutoCloseable closeable) {
                closeable.close();
            }
        }
    }

    private Connection acquire(String username, String password, boolean withCredentials) throws SQLException {
        int size = dataSources.size();
        int start = Math.floorMod(next.getAndIncrement(), size);
        SQLException lastFailure = null;
        for (int offset = 0; offset < size; offset++) {
            int index = (start + offset) % size;
            long until = unhealthyUntil.get(index);
            boolean probing = false;
            if (until != 0L) {
                long now = clock.millis();
                // 退避期内跳过；期满后只允许一个请求探测，其他并发请求继续跳过，避免同时卡在连接超时上。
                if (until > now || !unhealthyUntil.compareAndSet(index, until, now + backoffMillis)) {
                    continue;
                }
                probing = true;
            }
            try {
                Connection connection = open(dataSources.get(index), username, password, withCredentials);
                if (probing) {
                    unhealthyUntil.set(index, 0L);
                    log.info("Read replica #{} recovered", index);
                }
                return connection;
            } catch (SQLException | RuntimeException ex) {
                unhealthyUntil.set(index, clock.millis() + backoffMillis);
                log.warn("Read replica #{} is unavailable, skipping it for {} ms: {}", index, backoffMillis,
                        ex.getMessage());
                lastFailure = ex instanceof SQLException sqlException
                        ? sqlException
                        : new SQLException("read replica #" + index + " is unavailable", ex);
            }
        }
        if (fallback != null) {
            log.debug("No healthy read replica, falling back to the primary data source");
            return open(fallback, username, password, withCredentials);
        }
        if (lastFailure != null) {
            throw lastFailure;
        }
        throw new SQLException("no healthy read replica is available and fallback to primary is disabled");
    }

    private static Connection open(DataSource dataSource, String username, String password, boolean withCredentials)
            throws SQLException {
        return withCredentials ? dataSource.getConnection(username, password) : dataSource.getConnection();
    }
}
