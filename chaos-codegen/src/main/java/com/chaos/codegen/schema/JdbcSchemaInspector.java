package com.chaos.codegen.schema;

import com.chaos.codegen.naming.DefaultNamingStrategy;
import com.chaos.codegen.naming.NamingStrategy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import javax.sql.DataSource;

/**
 * 基于标准 JDBC {@link DatabaseMetaData} 的跨数据库表结构逆向探查器（支持 MySQL、PostgreSQL、H2）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class JdbcSchemaInspector {

    private final NamingStrategy namingStrategy;

    public JdbcSchemaInspector() {
        this(new DefaultNamingStrategy());
    }

    public JdbcSchemaInspector(NamingStrategy namingStrategy) {
        this.namingStrategy = Objects.requireNonNull(namingStrategy, "namingStrategy must not be null");
    }

    /**
     * 从数据源批量读取指定表名的元数据。
     *
     * @param dataSource JDBC 数据源
     * @param tableNames 待逆向的表名列表（为空时读取当前库全部用户表）
     * @return 表模型列表
     */
    public List<TableModel> inspectTables(DataSource dataSource, Collection<String> tableNames) {
        Objects.requireNonNull(dataSource, "dataSource must not be null");
        try (Connection connection = dataSource.getConnection()) {
            return inspectTables(connection, tableNames);
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to inspect database schema via JDBC", ex);
        }
    }

    /**
     * 从活动连接批量读取表结构元数据。
     *
     * @param connection JDBC 连接
     * @param tableNames 待逆向的表名集合（为空时扫描当前 catalog/schema 全部表）
     * @return 表模型列表
     * @throws SQLException JDBC 元数据查询失败时抛出
     */
    public List<TableModel> inspectTables(Connection connection, Collection<String> tableNames) throws SQLException {
        Objects.requireNonNull(connection, "connection must not be null");
        DatabaseMetaData meta = connection.getMetaData();
        String catalog = connection.getCatalog();
        String schema = connection.getSchema();
        Set<String> filterLower = new LinkedHashSet<>();
        if (tableNames != null) {
            tableNames.stream()
                    .filter(Objects::nonNull)
                    .map(s -> s.trim().toLowerCase(Locale.ROOT))
                    .filter(s -> !s.isEmpty())
                    .forEach(filterLower::add);
        }
        List<TableModel> result = new ArrayList<>();
        try (ResultSet tables = meta.getTables(catalog, schema, "%", new String[]{"TABLE"})) {
            while (tables.next()) {
                String actualTableName = tables.getString("TABLE_NAME");
                if (!filterLower.isEmpty() && !filterLower.contains(actualTableName.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                String remarks = tables.getString("REMARKS");
                List<ColumnModel> columns = readColumns(meta, catalog, schema, actualTableName);
                if (!columns.isEmpty()) {
                    result.add(new TableModel(
                            actualTableName,
                            namingStrategy.tableToEntityName(actualTableName),
                            remarks,
                            columns));
                }
            }
        }
        return List.copyOf(result);
    }

    private List<ColumnModel> readColumns(
            DatabaseMetaData meta, String catalog, String schema, String tableName) throws SQLException {
        Set<String> pkColumns = new LinkedHashSet<>();
        try (ResultSet pks = meta.getPrimaryKeys(catalog, schema, tableName)) {
            while (pks.next()) {
                pkColumns.add(pks.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
            }
        }
        List<ColumnModel> columns = new ArrayList<>();
        try (ResultSet cols = meta.getColumns(catalog, schema, tableName, "%")) {
            while (cols.next()) {
                String colName = cols.getString("COLUMN_NAME");
                int dataType = cols.getInt("DATA_TYPE");
                String typeName = cols.getString("TYPE_NAME");
                int size = cols.getInt("COLUMN_SIZE");
                boolean nullable = cols.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls;
                String remarks = cols.getString("REMARKS");
                boolean isPk = pkColumns.contains(colName.toLowerCase(Locale.ROOT));
                SqlTypeMapper.MappedJavaType mapped = SqlTypeMapper.mapJdbcType(dataType, typeName, size);
                columns.add(new ColumnModel(
                        colName,
                        namingStrategy.columnToFieldName(colName),
                        mapped.javaType(),
                        mapped.javaImport(),
                        isPk,
                        nullable,
                        "String".equals(mapped.javaType()) ? Math.max(0, size) : 0,
                        remarks));
            }
        }
        return columns;
    }
}
