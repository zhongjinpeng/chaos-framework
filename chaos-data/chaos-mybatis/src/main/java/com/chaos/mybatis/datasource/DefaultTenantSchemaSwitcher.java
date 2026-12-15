package com.chaos.mybatis.datasource;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 支持 PostgreSQL、H2 与 MySQL 方言的安全白名单 Schema 切换器默认实现。
 *
 * <p>所有进入 SQL 或 JDBC 元数据调用的 Schema 名称均强制通过 {@code ^[A-Za-z_][A-Za-z0-9_]{0,62}$}
 * 标识符白名单校验，并在连接关闭归还连接池前自动切回原默认 Schema。</p>
 *
 * <p>PostgreSQL 未配置默认 Schema 时通过 {@code SHOW search_path} 捕获完整的原始搜索路径（如
 * {@code "$user", public, ext}），归还前用 {@code set_config('search_path', ?, false)} 原样恢复。</p>
 *
 * <p>若归还前恢复原 Schema 失败，连接会先被 {@link Connection#abort(java.util.concurrent.Executor)} 物理中止再交还连接池，
 * 避免绑定其他租户 Schema 的连接被后续请求复用；驱动不支持 abort 时异常会作为 suppressed 一并抛出。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class DefaultTenantSchemaSwitcher implements TenantSchemaSwitcher {

    private static final Pattern SAFE_SCHEMA_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");

    private final String defaultSchema;

    private final Function<String, String> schemaNameMapper;

    /**
     * 使用连接自身初始 Schema 与恒等命名映射创建切换器。
     */
    public DefaultTenantSchemaSwitcher() {
        this("", Function.identity());
    }

    /**
     * 使用指定默认恢复 Schema 与租户 Schema 命名转换函数创建切换器。
     *
     * @param defaultSchema 归还连接时恢复的默认 Schema（为空时自动读取连接进入前的初始 Schema）
     * @param schemaNameMapper 租户 ID 到目标数据库 Schema 名的映射函数
     */
    public DefaultTenantSchemaSwitcher(String defaultSchema, Function<String, String> schemaNameMapper) {
        String normalizedDefault = defaultSchema == null ? "" : defaultSchema.trim();
        if (!normalizedDefault.isEmpty()) {
            validateSchemaIdentifier(normalizedDefault);
        }
        this.defaultSchema = normalizedDefault;
        this.schemaNameMapper = Objects.requireNonNull(schemaNameMapper, "schemaNameMapper must not be null");
    }

    /**
     * 校验并返回安全的 SQL Schema 标识符。
     *
     * @param identifier 待校验的 Schema 名称
     * @return 去首尾空白后的合法标识符
     * @throws IllegalArgumentException 标识符为空或包含非白名单字符时抛出
     */
    public static String validateSchemaIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            throw new IllegalArgumentException("Schema identifier must not be blank");
        }
        String trimmed = identifier.trim();
        if (!SAFE_SCHEMA_IDENTIFIER.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "Illegal SQL schema identifier (length=" + trimmed.length() + ")");
        }
        return trimmed;
    }

    @Override
    public Connection switchSchema(Connection connection, String tenantOrSchema) throws SQLException {
        Objects.requireNonNull(connection, "connection must not be null");
        String mapped = schemaNameMapper.apply(tenantOrSchema);
        String targetSchema = validateSchemaIdentifier(mapped);
        Dialect dialect = detectDialect(connection);
        RestoreTarget restoreTarget = capturePreviousSchema(connection, dialect);
        applySchema(connection, dialect, targetSchema);
        return wrapRestoringConnection(connection, dialect, restoreTarget);
    }

    private RestoreTarget capturePreviousSchema(Connection connection, Dialect dialect) throws SQLException {
        if (!defaultSchema.isEmpty()) {
            return RestoreTarget.schema(defaultSchema);
        }
        if (dialect == Dialect.POSTGRESQL) {
            String searchPath = showSearchPath(connection);
            if (searchPath != null) {
                return new RestoreTarget(null, searchPath);
            }
        }
        String current = dialect == Dialect.MYSQL ? connection.getCatalog() : connection.getSchema();
        if (current != null && !current.isBlank() && SAFE_SCHEMA_IDENTIFIER.matcher(current.trim()).matches()) {
            return RestoreTarget.schema(current.trim());
        }
        return RestoreTarget.schema(switch (dialect) {
            case POSTGRESQL -> "public";
            case H2 -> "PUBLIC";
            case MYSQL, GENERIC -> "";
        });
    }

    /**
     * 读取 PostgreSQL 当前完整 search_path；读取不到时返回 {@code null}，回退到 {@link Connection#getSchema()}。
     */
    private static String showSearchPath(Connection connection) throws SQLException {
        Statement stmt = connection.createStatement();
        if (stmt == null) {
            return null;
        }
        try (stmt) {
            ResultSet rs = stmt.executeQuery("SHOW search_path");
            if (rs == null) {
                return null;
            }
            try (rs) {
                if (!rs.next()) {
                    return null;
                }
                String value = rs.getString(1);
                return value == null ? null : value.trim();
            }
        }
    }

    /**
     * 原样恢复 PostgreSQL search_path；以绑定参数传值，不拼接 SQL。
     */
    private static void restoreSearchPath(Connection connection, String searchPath) throws SQLException {
        PreparedStatement ps = connection.prepareStatement("SELECT set_config('search_path', ?, false)");
        if (ps == null) {
            throw new SQLException("Unable to prepare search_path restore statement");
        }
        try (ps) {
            ps.setString(1, searchPath);
            ps.execute();
        }
    }

    private static void applySchema(Connection connection, Dialect dialect, String schema) throws SQLException {
        switch (dialect) {
            case POSTGRESQL -> executeOrSetSchema(connection, "SET search_path TO " + schema, schema);
            case H2 -> executeOrSetSchema(connection, "SET SCHEMA " + schema, schema);
            // 使用 JDBC 标准 setCatalog 而不是 USE 语句，HikariCP 才能追踪 catalog 脏状态。
            case MYSQL -> connection.setCatalog(schema);
            case GENERIC -> connection.setSchema(schema);
        }
    }

    private static void restorePostgres(Connection delegate, RestoreTarget target) throws SQLException {
        if (target.searchPath() != null) {
            restoreSearchPath(delegate, target.searchPath());
        } else if (target.schema() != null && !target.schema().isEmpty()) {
            applySchema(delegate, Dialect.POSTGRESQL, target.schema());
        } else {
            executeOrSetSchema(delegate, "RESET search_path", "public");
        }
    }

    private static void restoreSchemaSafely(Connection delegate, Dialect dialect, RestoreTarget target)
            throws SQLException {
        if (delegate.isClosed()) {
            return;
        }
        if (dialect == Dialect.POSTGRESQL) {
            try {
                restorePostgres(delegate, target);
            } catch (SQLException ex) {
                // PostgreSQL 中止事务下执行 SET search_path 会失败；先回滚再 RESET search_path，避免脏 schema 归还连接池。
                if (!delegate.getAutoCommit()) {
                    try {
                        delegate.rollback();
                    } catch (SQLException rollbackEx) {
                        ex.addSuppressed(rollbackEx);
                        throw ex;
                    }
                    restorePostgres(delegate, target);
                    return;
                }
                throw ex;
            }
            return;
        }
        if (target.schema() != null && !target.schema().isEmpty()) {
            applySchema(delegate, dialect, target.schema());
        }
    }

    /**
     * 恢复失败时物理中止连接，防止仍绑定租户 Schema 的连接被连接池复用。
     */
    private static void abortQuietly(Connection delegate, SQLException primaryError) {
        try {
            delegate.abort(Runnable::run);
        } catch (SQLException | RuntimeException abortEx) {
            primaryError.addSuppressed(abortEx);
        }
    }

    private static void executeOrSetSchema(Connection connection, String sql, String fallbackSchema) throws SQLException {
        Statement stmt = connection.createStatement();
        if (stmt != null) {
            try (stmt) {
                stmt.execute(sql);
                return;
            }
        }
        connection.setSchema(fallbackSchema);
    }

    private static Dialect detectDialect(Connection connection) {
        try {
            DatabaseMetaData metaData = connection.getMetaData();
            if (metaData == null) {
                return Dialect.GENERIC;
            }
            String url = metaData.getURL();
            if (url != null) {
                String lowerUrl = url.toLowerCase(Locale.ROOT);
                if (lowerUrl.startsWith("jdbc:postgresql:")) {
                    return Dialect.POSTGRESQL;
                }
                if (lowerUrl.startsWith("jdbc:h2:")) {
                    return Dialect.H2;
                }
                if (lowerUrl.startsWith("jdbc:mysql:") || lowerUrl.startsWith("jdbc:mariadb:")) {
                    return Dialect.MYSQL;
                }
            }
            String product = metaData.getDatabaseProductName();
            if (product != null) {
                String lowerProduct = product.toLowerCase(Locale.ROOT);
                if (lowerProduct.contains("postgresql")) {
                    return Dialect.POSTGRESQL;
                }
                if (lowerProduct.contains("h2")) {
                    return Dialect.H2;
                }
                if (lowerProduct.contains("mysql") || lowerProduct.contains("mariadb")) {
                    return Dialect.MYSQL;
                }
            }
        } catch (SQLException ignored) {
            return Dialect.GENERIC;
        }
        return Dialect.GENERIC;
    }

    private static Connection wrapRestoringConnection(Connection delegate, Dialect dialect, RestoreTarget restoreTarget) {
        AtomicBoolean closed = new AtomicBoolean(false);
        InvocationHandler handler = (Object proxy, Method method, Object[] args) -> {
            String methodName = method.getName();
            if ("equals".equals(methodName) && method.getParameterCount() == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(methodName) && method.getParameterCount() == 0) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(methodName) && method.getParameterCount() == 0) {
                return "TenantSchemaRestoringConnection[" + delegate + "]";
            }
            if ("unwrap".equals(methodName) && method.getParameterCount() == 1 && args[0] instanceof Class<?> iface) {
                if (iface.isInstance(proxy)) {
                    return proxy;
                }
                return delegate.unwrap(iface);
            }
            if ("isWrapperFor".equals(methodName) && method.getParameterCount() == 1 && args[0] instanceof Class<?> iface) {
                return iface.isInstance(proxy) || delegate.isWrapperFor(iface);
            }
            if ("close".equals(methodName) && method.getParameterCount() == 0) {
                if (closed.compareAndSet(false, true)) {
                    SQLException primaryError = null;
                    try {
                        restoreSchemaSafely(delegate, dialect, restoreTarget);
                    } catch (SQLException ex) {
                        primaryError = ex;
                        // 连接仍处于其他租户 Schema：先物理中止，再 close 释放连接池占位，不能以脏状态复用。
                        abortQuietly(delegate, ex);
                    } finally {
                        try {
                            delegate.close();
                        } catch (SQLException closeEx) {
                            if (primaryError != null) {
                                primaryError.addSuppressed(closeEx);
                            } else {
                                primaryError = closeEx;
                            }
                        }
                    }
                    if (primaryError != null) {
                        throw primaryError;
                    }
                }
                return null;
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException ex) {
                throw ex.getTargetException();
            }
        };
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                handler);
    }

    /**
     * 归还前恢复目标：PostgreSQL 完整 search_path 原文，或单个 Schema 名。
     */
    private record RestoreTarget(String schema, String searchPath) {

        static RestoreTarget schema(String schema) {
            return new RestoreTarget(schema, null);
        }
    }

    private enum Dialect {
        POSTGRESQL,
        H2,
        MYSQL,
        GENERIC
    }
}
