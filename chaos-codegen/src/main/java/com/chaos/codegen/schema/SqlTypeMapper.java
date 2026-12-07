package com.chaos.codegen.schema;

import java.sql.Types;
import java.util.Locale;

/**
 * 多数据库方言（MySQL / PostgreSQL / H2）字段类型到 Java 21 类型的标准映射器。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class SqlTypeMapper {

    private SqlTypeMapper() {
    }

    /**
     * 根据 JDBC {@link Types} 与底层类型名称映射为 Java 类型与导入包。
     *
     * @param jdbcType JDBC 类型常量
     * @param typeName 数据库底层类型名称
     * @param size 列精度或长度
     * @return Java 类型结果
     */
    public static MappedJavaType mapJdbcType(int jdbcType, String typeName, int size) {
        String normalizedType = typeName == null ? "" : typeName.trim().toUpperCase(Locale.ROOT);
        if (normalizedType.contains("BOOL") || (jdbcType == Types.BIT && size == 1)) {
            return new MappedJavaType("Boolean", "");
        }
        return switch (jdbcType) {
            case Types.BIGINT -> new MappedJavaType("Long", "");
            case Types.INTEGER, Types.SMALLINT, Types.TINYINT ->
                    normalizedType.startsWith("TINYINT") && size == 1
                            ? new MappedJavaType("Boolean", "")
                            : new MappedJavaType("Integer", "");
            case Types.DECIMAL, Types.NUMERIC -> new MappedJavaType("BigDecimal", "java.math.BigDecimal");
            case Types.FLOAT, Types.REAL, Types.DOUBLE -> new MappedJavaType("Double", "");
            case Types.BOOLEAN -> new MappedJavaType("Boolean", "");
            case Types.DATE -> new MappedJavaType("LocalDate", "java.time.LocalDate");
            case Types.TIME, Types.TIME_WITH_TIMEZONE -> new MappedJavaType("LocalTime", "java.time.LocalTime");
            case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE ->
                    normalizedType.contains("TIMESTAMPTZ") || jdbcType == Types.TIMESTAMP_WITH_TIMEZONE
                            ? new MappedJavaType("Instant", "java.time.Instant")
                            : new MappedJavaType("LocalDateTime", "java.time.LocalDateTime");
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB ->
                    new MappedJavaType("byte[]", "");
            default -> mapBySqlTypeName(normalizedType);
        };
    }

    /**
     * 根据 SQL DDL 类型声明字符串推断对应的 Java 类型。
     *
     * @param rawSqlType SQL 类型表达式（如 {@code VARCHAR(64)}、{@code DECIMAL(18,2)}、{@code TIMESTAMPTZ}）
     * @return Java 类型结果
     */
    public static MappedJavaType mapBySqlTypeName(String rawSqlType) {
        String upper = rawSqlType == null ? "" : rawSqlType.trim().toUpperCase(Locale.ROOT);
        if (upper.startsWith("BIGINT") || upper.startsWith("INT8") || upper.startsWith("BIGSERIAL")) {
            return new MappedJavaType("Long", "");
        }
        if (upper.equals("TINYINT(1)") || upper.startsWith("BOOL")) {
            return new MappedJavaType("Boolean", "");
        }
        if (upper.startsWith("INT") || upper.startsWith("SMALLINT") || upper.startsWith("TINYINT") || upper.startsWith("SERIAL")) {
            return new MappedJavaType("Integer", "");
        }
        if (upper.startsWith("DECIMAL") || upper.startsWith("NUMERIC") || upper.startsWith("MONEY")) {
            return new MappedJavaType("BigDecimal", "java.math.BigDecimal");
        }
        if (upper.startsWith("DOUBLE") || upper.startsWith("FLOAT")) {
            return new MappedJavaType("Double", "");
        }
        if (upper.startsWith("TIMESTAMPTZ") || upper.contains("WITH TIME ZONE")) {
            return new MappedJavaType("Instant", "java.time.Instant");
        }
        if (upper.startsWith("DATETIME") || upper.startsWith("TIMESTAMP")) {
            return new MappedJavaType("LocalDateTime", "java.time.LocalDateTime");
        }
        if (upper.equals("DATE")) {
            return new MappedJavaType("LocalDate", "java.time.LocalDate");
        }
        return new MappedJavaType("String", "");
    }

    /**
     * Java 类型映射结果。
     *
     * @param javaType 类型简名
     * @param javaImport 需要引入的完整包类名（{@code java.lang} 内置类型为空串）
     */
    public record MappedJavaType(String javaType, String javaImport) {
    }
}
