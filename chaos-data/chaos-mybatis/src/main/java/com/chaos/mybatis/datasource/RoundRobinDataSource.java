package com.chaos.mybatis.datasource;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.AbstractDataSource;

/**
 * 按轮询从多个只读副本获取连接的数据源，作为读写分离中的只读数据源。
 *
 * <p>不做健康检查：某个副本不可用时，轮询到它的请求会失败。副本较多或需要故障摘除时，
 * 在数据库前放置负载均衡（如 ProxySQL、云数据库只读地址），这里只配置一个副本地址。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RoundRobinDataSource extends AbstractDataSource implements AutoCloseable {

    private final List<DataSource> dataSources;

    private final AtomicInteger next = new AtomicInteger();

    /**
     * 创建轮询数据源。
     *
     * @param dataSources 只读副本，至少一个
     */
    public RoundRobinDataSource(List<DataSource> dataSources) {
        Objects.requireNonNull(dataSources, "dataSources must not be null");
        if (dataSources.isEmpty()) {
            throw new IllegalArgumentException("at least one replica data source is required");
        }
        this.dataSources = List.copyOf(dataSources);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return select().getConnection();
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return select().getConnection(username, password);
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
     * 关闭实现了 {@link AutoCloseable} 的副本连接池。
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

    private DataSource select() {
        return dataSources.get(Math.floorMod(next.getAndIncrement(), dataSources.size()));
    }
}
