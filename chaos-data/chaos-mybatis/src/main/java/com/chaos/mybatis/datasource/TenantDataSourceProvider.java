package com.chaos.mybatis.datasource;

import java.util.Optional;
import javax.sql.DataSource;

/**
 * 多租户独立数据库（{@code DATABASE} 隔离模式）动态数据源提供者。
 *
 * <p>当 {@link ChaosDynamicRoutingDataSource} 检测到当前租户处于独立数据库隔离模式且静态路由表未预注册
 * {@code "tenant:<tenantId>"} 时，调用本接口按需解析或懒加载对应租户连接池。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface TenantDataSourceProvider {

    /**
     * 按租户标识解析对应的独立数据库 {@link DataSource}。
     *
     * @param tenantId 租户标识
     * @return 租户数据源；不存在或未开通时返回 {@link Optional#empty()}
     */
    Optional<DataSource> resolve(String tenantId);
}
