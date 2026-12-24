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

    /**
     * 各租户数据源最近一次被取用的时间（{@link System#nanoTime()}）。
     */
    private final ConcurrentMap<String, Long> tenantLastAccessNanos = new ConcurrentHashMap<>();

    /**
     * 已被空闲淘汰、等待下一轮再关闭的数据源：留出一轮间隔，让刚取到引用的线程完成取连接。
     */
    private final java.util.List<DataSource> retiredTenantDataSources = new java.util.ArrayList<>();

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
        tenantLastAccessNanos.put(tenantId, System.nanoTime());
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

    /**
     * 淘汰指定租户已缓存的动态数据源，下次访问时重新向 {@link TenantDataSourceProvider} 获取。
     *
     * <p>用于租户改密、迁库或下线之后：缓存的连接池仍指向旧地址，不淘汰只能重启实例。被淘汰的数据源如果实现了
     * {@link AutoCloseable} 会被立即关闭，仍在使用其连接的事务会失败，应在该租户流量已切走后调用。
     * 静态路由表（配置的固定数据源）不受影响。</p>
     *
     * @param tenantId 租户 ID
     * @return 存在缓存并已淘汰时返回 {@code true}
     * @since 4.4.0
     */
    public boolean evictTenantDataSource(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return false;
        }
        tenantLastAccessNanos.remove(tenantId.trim());
        DataSource removed = dynamicTenantDataSources.remove(tenantId.trim());
        schemaDataSources.remove(tenantId.trim());
        if (removed == null) {
            return false;
        }
        closeQuietly(removed);
        return true;
    }

    /**
     * 淘汰全部已缓存的动态租户数据源，语义同 {@link #evictTenantDataSource(String)}。
     *
     * @return 被淘汰的数据源数量
     * @since 4.4.0
     */
    public int evictAllTenantDataSources() {
        int evicted = 0;
        for (String tenantId : java.util.List.copyOf(dynamicTenantDataSources.keySet())) {
            if (evictTenantDataSource(tenantId)) {
                evicted++;
            }
        }
        return evicted;
    }

    /**
     * 当前已缓存动态数据源的租户 ID 快照，供运维端点或指标使用。
     *
     * @return 租户 ID 集合
     * @since 4.4.0
     */
    public java.util.Set<String> cachedTenantIds() {
        return java.util.Set.copyOf(dynamicTenantDataSources.keySet());
    }

    /**
     * 淘汰超过指定时长没有被取用的动态租户数据源，释放连接池。
     *
     * <p>被淘汰的数据源不会立即关闭，而是在下一次调用本方法时关闭，避免与刚取到引用、尚未取连接的线程竞争；
     * 租户再次访问时由 {@link TenantDataSourceProvider} 重新创建。空闲时长应大于最长的事务耗时：
     * 这里按"最近一次取连接"计时，不感知仍被长事务占用的连接。</p>
     *
     * @param idleFor 空闲时长，为 {@code null}、零或负数时不淘汰
     * @return 本次淘汰的数据源个数
     * @since 4.4.0
     */
    public int evictIdleTenantDataSources(java.time.Duration idleFor) {
        java.util.List<DataSource> toClose;
        synchronized (retiredTenantDataSources) {
            toClose = java.util.List.copyOf(retiredTenantDataSources);
            retiredTenantDataSources.clear();
        }
        toClose.forEach(this::closeQuietly);
        if (idleFor == null || idleFor.isZero() || idleFor.isNegative()) {
            return 0;
        }
        long now = System.nanoTime();
        long idleNanos = idleFor.toNanos();
        int evicted = 0;
        for (String tenantId : java.util.List.copyOf(dynamicTenantDataSources.keySet())) {
            Long lastAccess = tenantLastAccessNanos.get(tenantId);
            if (lastAccess != null && now - lastAccess < idleNanos) {
                continue;
            }
            DataSource removed = dynamicTenantDataSources.remove(tenantId);
            if (removed == null) {
                continue;
            }
            tenantLastAccessNanos.remove(tenantId, lastAccess);
            synchronized (retiredTenantDataSources) {
                retiredTenantDataSources.add(removed);
            }
            evicted++;
        }
        return evicted;
    }

    private void closeQuietly(DataSource dataSource) {
        if (dataSource instanceof AutoCloseable closeable && dataSource != primaryDataSource
                && !staticTargetDataSources.containsValue(dataSource)) {
            try {
                closeable.close();
            } catch (Exception ex) {
                logger.warn("Failed to close evicted tenant DataSource", ex);
            }
        }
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
        tenantLastAccessNanos.clear();
        schemaDataSources.clear();
        java.util.List<DataSource> retired;
        synchronized (retiredTenantDataSources) {
            retired = java.util.List.copyOf(retiredTenantDataSources);
            retiredTenantDataSources.clear();
        }
        retired.forEach(this::closeQuietly);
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
