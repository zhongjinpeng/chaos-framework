package com.chaos.mybatis.datasource;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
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
        String restoreTarget = capturePreviousSchema(connection, dialect);
        applySchema(connection, dialect, targetSchema);
        return wrapRestoringConnection(connection, dialect, restoreTarget);
    }

    private String capturePreviousSchema(Connection connection, Dialect dialect) throws SQLException {
        if (!defaultSchema.isEmpty()) {
            return defaultSchema;
        }
        String current = dialect == Dialect.MYSQL ? connection.getCatalog() : connection.getSchema();
        if (current != null && !current.isBlank() && SAFE_SCHEMA_IDENTIFIER.matcher(current.trim()).matches()) {
            return current.trim();
        }
        return switch (dialect) {
            case POSTGRESQL -> "public";
            case H2 -> "PUBLIC";
            case MYSQL, GENERIC -> "";
        };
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

    private static void restoreSchemaSafely(Connection delegate, Dialect dialect, String restoreSchema)
            throws SQLException {
        if (delegate.isClosed()) {
            return;
        }
        if (dialect == Dialect.POSTGRESQL) {
            try {
                if (restoreSchema != null && !restoreSchema.isEmpty()) {
                    applySchema(delegate, dialect, restoreSchema);
                } else {
                    executeOrSetSchema(delegate, "RESET search_path", "public");
                }
            } catch (SQLException ex) {
                // PostgreSQL 中止事务下执行 SET search_path 会失败；先回滚再 RESET search_path，避免脏 schema 归还连接池。
                if (!delegate.getAutoCommit()) {
                    try {
                        delegate.rollback();
                    } catch (SQLException rollbackEx) {
                        ex.addSuppressed(rollbackEx);
                        throw ex;
                    }
                    if (restoreSchema != null && !restoreSchema.isEmpty()) {
                        applySchema(delegate, dialect, restoreSchema);
                    } else {
                        executeOrSetSchema(delegate, "RESET search_path", "public");
                    }
                    return;
                }
                throw ex;
            }
            return;
        }
        if (restoreSchema != null && !restoreSchema.isEmpty()) {
            applySchema(delegate, dialect, restoreSchema);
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

    private static Connection wrapRestoringConnection(Connection delegate, Dialect dialect, String restoreSchema) {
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
                        restoreSchemaSafely(delegate, dialect, restoreSchema);
                    } catch (SQLException ex) {
                        primaryError = ex;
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

    private enum Dialect {
        POSTGRESQL,
        H2,
        MYSQL,
        GENERIC
    }
}
