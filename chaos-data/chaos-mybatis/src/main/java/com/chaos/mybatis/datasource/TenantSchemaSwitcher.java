package com.chaos.mybatis.datasource;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * 多租户独立 Schema（{@code SCHEMA} 隔离模式）JDBC 连接切换器。
 *
 * <p>在借出物理连接时将当前会话切换至目标租户 Schema，并在调用 {@link Connection#close()} 归还连接池前
 * 自动恢复默认 Schema，防止连接复用导致跨租户 Schema 污染。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface TenantSchemaSwitcher {

    /**
     * 切换给定连接的 Schema 并返回在关闭时自动恢复原 Schema 的包装连接。
     *
     * @param connection 底层物理或池化连接
     * @param tenantOrSchema 租户标识或逻辑 Schema 名
     * @return 包装后的受控连接
     * @throws SQLException Schema 切换失败时抛出
     */
    Connection switchSchema(Connection connection, String tenantOrSchema) throws SQLException;
}
