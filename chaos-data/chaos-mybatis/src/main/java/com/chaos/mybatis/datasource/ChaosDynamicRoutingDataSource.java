package com.chaos.mybatis.datasource;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

/**
 * 基于 {@link DataSourceContextHolder} 与多租户物理隔离模式的动态多数据源路由器。
 *
 * <p>路由优先级：</p>
 * <ol>
 *     <li>显式声明的 {@link DataSourceRoute} / {@link DataSourceContextHolder#peek()} 栈顶路由键；</li>
 *     <li>当前线程租户隔离模式（{@code DATABASE -> "tenant:<tenantId>"}，支持静态路由表或 {@link TenantDataSourceProvider}
 *     按需懒加载；{@code SCHEMA -> "schema:<tenantId>"}，在借出连接时安全切换 Schema 并在归还连接池时自动恢复默认 Schema）；</li>
 *     <li>默认主数据源 {@code defaultRouteKey}。</li>
 * </ol>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosDynamicRoutingDataSource extends AbstractRoutingDataSource implements AutoCloseable {

    /**
     * 独立数据库（{@code DATABASE}）租户路由键前缀。
     */
    public static final String TENANT_ROUTE_PREFIX = "tenant:";

    /**
     * 独立 Schema（{@code SCHEMA}）租户路由键前缀。
     */
    public static final String SCHEMA_ROUTE_PREFIX = "schema:";

    private final String defaultRouteKey;

    private final DataSource primaryDataSource;

    private final Map<String, DataSource> staticTargetDataSources;

    private final ConcurrentMap<String, DataSource> dynamicTenantDataSources = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, DataSource> schemaDataSources = new ConcurrentHashMap<>();

    private volatile TenantRouteResolver tenantRouteResolver;

    private volatile TenantDataSourceProvider tenantDataSourceProvider;

    private volatile TenantSchemaSwitcher tenantSchemaSwitcher;

    /**
     * 使用默认主数据源与候选路由表创建动态路由数据源。
     *
     * @param defaultRouteKey 默认数据源逻辑键
     * @param defaultDataSource 默认主数据源实例
     * @param targetDataSources 全部候选数据源映射（键为逻辑路由名称）
     */
    public ChaosDynamicRoutingDataSource(
            String defaultRouteKey,
            DataSource defaultDataSource,
            Map<String, DataSource> targetDataSources) {
        this(
                defaultRouteKey,
                defaultDataSource,
                targetDataSources,
                TenantRouteResolver.defaultResolver(),
                null,
                new DefaultTenantSchemaSwitcher());
    }

    /**
     * 使用默认主数据源、静态候选表及动态租户数据源提供者创建路由器。
     *
     * @param defaultRouteKey 默认数据源逻辑键
     * @param defaultDataSource 默认主数据源实例
     * @param targetDataSources 静态候选数据源映射
     * @param tenantDataSourceProvider 动态租户独立库提供者（可为 {@code null}）
     */
    public ChaosDynamicRoutingDataSource(
            String defaultRouteKey,
            DataSource defaultDataSource,
            Map<String, DataSource> targetDataSources,
            TenantDataSourceProvider tenantDataSourceProvider) {
        this(
                defaultRouteKey,
                defaultDataSource,
                targetDataSources,
                TenantRouteResolver.defaultResolver(),
                tenantDataSourceProvider,
                new DefaultTenantSchemaSwitcher());
    }

    /**
     * 使用完整自定义策略创建多数据源与多租户路由器。
     *
     * @param defaultRouteKey 默认数据源逻辑键
     * @param defaultDataSource 默认主数据源实例
     * @param targetDataSources 静态候选数据源映射
     * @param tenantRouteResolver 租户路由键解析器
     * @param tenantDataSourceProvider 动态租户独立库提供者（可为 {@code null}）
     * @param tenantSchemaSwitcher 独立 Schema 连接切换器
     */
    public ChaosDynamicRoutingDataSource(
            String defaultRouteKey,
            DataSource defaultDataSource,
            Map<String, DataSource> targetDataSources,
            TenantRouteResolver tenantRouteResolver,
            TenantDataSourceProvider tenantDataSourceProvider,
            TenantSchemaSwitcher tenantSchemaSwitcher) {
        if (defaultRouteKey == null || defaultRouteKey.isBlank()) {
            throw new IllegalArgumentException("defaultRouteKey must not be blank");
        }
        Objects.requireNonNull(defaultDataSource, "defaultDataSource must not be null");
        Objects.requireNonNull(targetDataSources, "targetDataSources must not be null");
        this.defaultRouteKey = defaultRouteKey.strip();
        this.primaryDataSource = defaultDataSource;
        this.staticTargetDataSources = Map.copyOf(targetDataSources);
        this.tenantRouteResolver = tenantRouteResolver == null
                ? TenantRouteResolver.defaultResolver()
                : tenantRouteResolver;
        this.tenantDataSourceProvider = tenantDataSourceProvider;
        this.tenantSchemaSwitcher = tenantSchemaSwitcher == null
                ? new DefaultTenantSchemaSwitcher()
                : tenantSchemaSwitcher;
        setDefaultTargetDataSource(defaultDataSource);
        setTargetDataSources(Map.copyOf(targetDataSources));
        setLenientFallback(false);
        afterPropertiesSet();
    }

    /**
     * 绑定或替换动态租户独立数据库提供者。
     *
     * @param tenantDataSourceProvider 租户数据源提供者
     */
    public void setTenantDataSourceProvider(TenantDataSourceProvider tenantDataSourceProvider) {
        this.tenantDataSourceProvider = tenantDataSourceProvider;
    }

    /**
     * 绑定或替换租户 Schema 切换器。
     *
     * @param tenantSchemaSwitcher Schema 切换器
     */
    public void setTenantSchemaSwitcher(TenantSchemaSwitcher tenantSchemaSwitcher) {
        this.tenantSchemaSwitcher = Objects.requireNonNull(tenantSchemaSwitcher, "tenantSchemaSwitcher must not be null");
        this.schemaDataSources.clear();
    }

    @Override
    protected Object determineCurrentLookupKey() {
        return DataSourceContextHolder.peek()
                .or(() -> tenantRouteResolver.resolveRouteKey())
                .orElse(defaultRouteKey);
    }

    @Override
    protected DataSource determineTargetDataSource() {
        Object lookupKey = determineCurrentLookupKey();
        if (lookupKey instanceof String key) {
            DataSource staticMatch = staticTargetDataSources.get(key);
            if (staticMatch != null) {
                return staticMatch;
            }
            if (defaultRouteKey.equals(key)) {
                return primaryDataSource;
            }
            if (key.startsWith(TENANT_ROUTE_PREFIX)) {
                String tenantId = key.substring(TENANT_ROUTE_PREFIX.length()).trim();
                return resolveDynamicTenantDataSource(tenantId, key);
            }
            if (key.startsWith(SCHEMA_ROUTE_PREFIX)) {
                String schemaTarget = key.substring(SCHEMA_ROUTE_PREFIX.length()).trim();
                return resolveSchemaSwitchingDataSource(schemaTarget, key);
            }
        }
        return super.determineTargetDataSource();
    }

    private DataSource resolveDynamicTenantDataSource(String tenantId, String routeKey) {
        if (tenantId.isEmpty()) {
            throw new IllegalStateException("Tenant id must not be blank for route: " + routeKey);
        }
        DataSource cached = dynamicTenantDataSources.get(tenantId);
        if (cached != null) {
            return cached;
        }
        TenantDataSourceProvider provider = this.tenantDataSourceProvider;
        if (provider == null) {
            throw new IllegalStateException(
                    "Cannot determine tenant DataSource for lookup key [" + routeKey
                            + "]: no static target or TenantDataSourceProvider registered");
        }
        DataSource resolved = dynamicTenantDataSources.computeIfAbsent(
                tenantId,
                id -> provider.resolve(id).orElse(null));
        if (resolved == null) {
            throw new IllegalStateException(
                    "TenantDataSourceProvider returned empty DataSource for tenant [" + tenantId + "]");
        }
        return resolved;
    }

    private DataSource resolveSchemaSwitchingDataSource(String schemaTarget, String routeKey) {
        if (schemaTarget.isEmpty()) {
            throw new IllegalStateException("Schema target must not be blank for route: " + routeKey);
        }
        return schemaDataSources.computeIfAbsent(
                schemaTarget,
                target -> new SchemaSwitchingDataSource(primaryDataSource, tenantSchemaSwitcher, target));
    }

    @Override
    public void close() throws Exception {
        Exception firstError = null;
        for (DataSource ds : dynamicTenantDataSources.values()) {
            if (ds instanceof AutoCloseable closeable && ds != primaryDataSource) {
                try {
                    closeable.close();
                } catch (Exception ex) {
                    if (firstError == null) {
                        firstError = ex;
                    } else {
                        firstError.addSuppressed(ex);
                    }
                }
            }
        }
        dynamicTenantDataSources.clear();
        schemaDataSources.clear();
        if (firstError != null) {
            throw firstError;
        }
    }

    private static final class SchemaSwitchingDataSource extends AbstractDataSource {

        private final DataSource delegate;

        private final TenantSchemaSwitcher schemaSwitcher;

        private final String schemaTarget;

        private SchemaSwitchingDataSource(
                DataSource delegate,
                TenantSchemaSwitcher schemaSwitcher,
                String schemaTarget) {
            this.delegate = delegate;
            this.schemaSwitcher = schemaSwitcher;
            this.schemaTarget = schemaTarget;
        }

        @Override
        public Connection getConnection() throws SQLException {
            Connection raw = delegate.getConnection();
            try {
                return schemaSwitcher.switchSchema(raw, schemaTarget);
            } catch (SQLException | RuntimeException ex) {
                closeQuietly(raw, ex);
                throw ex;
            }
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            Connection raw = delegate.getConnection(username, password);
            try {
                return schemaSwitcher.switchSchema(raw, schemaTarget);
            } catch (SQLException | RuntimeException ex) {
                closeQuietly(raw, ex);
                throw ex;
            }
        }

        private static void closeQuietly(Connection raw, Throwable primary) {
            if (raw == null) {
                return;
            }
            try {
                raw.close();
            } catch (SQLException closeEx) {
                primary.addSuppressed(closeEx);
            }
        }
    }
}
