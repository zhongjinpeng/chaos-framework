package com.chaos.mybatis.datasource;

import com.chaos.mybatis.tenant.TenantIsolationSupport;
import java.util.Optional;

/**
 * 租户数据源路由键解析器。
 *
 * <p>将当前线程租户隔离上下文映射为 {@link ChaosDynamicRoutingDataSource} 可识别的逻辑路由键
 * （{@code DATABASE -> "tenant:<tenantId>"}、{@code SCHEMA -> "schema:<tenantId>"}、
 * {@code SHARED_SCHEMA -> Optional.empty()}）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface TenantRouteResolver {

    /**
     * 解析当前线程对应的租户动态数据源路由键。
     *
     * @return 租户路由键；共享表模式或无租户上下文时返回 {@link Optional#empty()}
     */
    Optional<String> resolveRouteKey();

    /**
     * 返回默认基于 {@code TenantContext} 的路由键解析器。
     *
     * @return 默认解析器
     */
    static TenantRouteResolver defaultResolver() {
        return () -> TenantIsolationSupport.current().flatMap(resolved -> {
            if (resolved.tenantId().isEmpty()) {
                return Optional.empty();
            }
            return switch (resolved.kind()) {
                case DATABASE -> Optional.of(ChaosDynamicRoutingDataSource.TENANT_ROUTE_PREFIX + resolved.tenantId());
                case SCHEMA -> Optional.of(ChaosDynamicRoutingDataSource.SCHEMA_ROUTE_PREFIX + resolved.tenantId());
                case SHARED_SCHEMA -> Optional.empty();
            };
        });
    }
}
