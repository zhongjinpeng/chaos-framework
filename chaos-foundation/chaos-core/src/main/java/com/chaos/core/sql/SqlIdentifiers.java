package com.chaos.core.sql;

import java.util.regex.Pattern;

/**
 * 校验要拼进 SQL 的表名。表名不能用占位符传参，框架自有表的表名又来自配置，拼接前必须经过这里，防止配置项变成注入入口。
 *
 * <p>只接受字母、数字、下划线，不支持带引号的标识符。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class SqlIdentifiers {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_]+");

    private static final Pattern TABLE_NAME = Pattern.compile("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)?");

    private SqlIdentifiers() {
    }

    /**
     * 校验表名，支持 {@code table} 与 {@code schema.table}。
     *
     * @param value 表名
     * @param label 出错时指明是哪个配置，例如 {@code outbox tableName}
     * @return 去掉首尾空白的表名
     * @throws IllegalArgumentException 表名为空或含有其它字符
     */
    public static String tableName(String value, String label) {
        return require(TABLE_NAME, value, label);
    }

    /**
     * 校验表名，为空时使用默认表名。
     *
     * @param value 表名
     * @param defaultName 默认表名
     * @param label 出错时指明是哪个配置
     * @return 可以安全拼接的表名
     * @throws IllegalArgumentException 表名含有其它字符
     */
    public static String tableName(String value, String defaultName, String label) {
        return tableName(value == null || value.isBlank() ? defaultName : value, label);
    }

    /**
     * 校验不带 schema 的单个标识符，例如表名前缀、列名。
     *
     * @param value 标识符
     * @param label 出错时指明是哪个配置
     * @return 去掉首尾空白的标识符
     * @throws IllegalArgumentException 标识符为空或含有其它字符
     */
    public static String identifier(String value, String label) {
        return require(IDENTIFIER, value, label);
    }

    private static String require(Pattern pattern, String value, String label) {
        String trimmed = value == null ? "" : value.trim();
        if (!pattern.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Illegal " + label + ": " + value);
        }
        return trimmed;
    }
}
