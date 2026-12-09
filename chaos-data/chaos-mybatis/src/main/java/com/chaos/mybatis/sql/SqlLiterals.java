package com.chaos.mybatis.sql;

import com.baomidou.mybatisplus.annotation.DbType;
import java.util.EnumSet;
import java.util.Set;
import net.sf.jsqlparser.expression.StringValue;

/**
 * 构造 SQL 字符串字面量的安全工具。
 *
 * <p>JSqlParser 的 {@link StringValue#toString()} 只在值两边拼单引号，不做任何转义。租户 ID、数据权限值
 * 直接 {@code new StringValue(value)} 时，{@code x' OR '1'='1} 会改写整条 SQL 的过滤条件。</p>
 *
 * <p>转义规则：</p>
 * <ul>
 *     <li>所有数据库：单引号 {@code '} 转为 {@code ''}（SQL 标准）；</li>
 *     <li>MySQL 同类数据库（MySQL、MariaDB、TiDB、OceanBase MySQL 模式等）：反斜杠 {@code \} 转为 {@code \\}。
 *     这些数据库默认把反斜杠当转义符，只转义单引号时 {@code \'} 仍可闭合字符串；</li>
 *     <li>已知按 SQL 标准把反斜杠当普通字符的数据库（Oracle、SQL Server、DB2、H2、HSQLDB、SQLite、Derby、Firebird）：
 *     反斜杠原样保留；</li>
 *     <li>其他数据库（PostgreSQL 及其衍生库、Kingbase、openGauss、DM 等）：<strong>拒绝包含反斜杠的值</strong>。
 *     PostgreSQL 在 {@code standard_conforming_strings=off} 时把反斜杠当转义符，而该开关是会话级配置、生成 SQL 时无法得知；
 *     无论是否转义反斜杠，总有一种配置下结果错误（不转义可被 {@code \' OR 1=1 --} 闭合字符串，转义则在标准模式下改变值），
 *     因此对未确认语义的方言一律拒绝，而不是猜测；</li>
 *     <li>{@code dbType} 为 {@code null} 时按 MySQL 规则转义反斜杠：在反斜杠转义型数据库上安全，在标准数据库上只会让值多出反斜杠
 *     （匹配不到数据），不会造成注入；</li>
 *     <li>拒绝 NUL 等控制字符，它们在不同驱动下的截断行为不可预测。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class SqlLiterals {

    /**
     * 已知字符串字面量中反斜杠为普通字符（不受会话配置影响）的数据库。
     */
    private static final Set<DbType> BACKSLASH_LITERAL_TYPES = EnumSet.of(
            DbType.ORACLE, DbType.ORACLE_12C, DbType.SQL_SERVER, DbType.SQL_SERVER2005, DbType.DB2,
            DbType.H2, DbType.HSQL, DbType.SQLITE, DbType.DERBY, DbType.FIREBIRD);

    private SqlLiterals() {
    }

    /**
     * 按数据库方言转义并创建字符串字面量。
     *
     * @param value 原始值
     * @param dbType 数据库类型，{@code null} 时按 MySQL 规则转义（同时转义反斜杠更保守）
     * @return 已转义的字面量表达式
     * @throws IllegalArgumentException 值包含控制字符，或在反斜杠语义不确定的方言下包含反斜杠
     */
    public static StringValue stringValue(String value, DbType dbType) {
        return new StringValue(escape(value, dbType));
    }

    /**
     * 按数据库方言转义字符串内容（不含两侧引号）。
     *
     * @param value 原始值
     * @param dbType 数据库类型，{@code null} 时按 MySQL 规则转义
     * @return 已转义的字面量内容
     * @throws IllegalArgumentException 值包含控制字符，或在反斜杠语义不确定的方言下包含反斜杠
     */
    public static String escape(String value, DbType dbType) {
        if (value == null) {
            return "";
        }
        boolean escapeBackslash = dbType == null || dbType.mysqlSameType();
        boolean backslashLiteral = dbType != null && BACKSLASH_LITERAL_TYPES.contains(dbType);
        StringBuilder builder = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if ((ch < 0x20 && ch != '\t') || ch == 0x7f) {
                throw new IllegalArgumentException("SQL literal must not contain control characters");
            }
            if (ch == '\'') {
                builder.append("''");
            } else if (ch == '\\' && escapeBackslash) {
                builder.append("\\\\");
            } else if (ch == '\\' && !backslashLiteral) {
                throw new IllegalArgumentException(
                        "SQL literal must not contain backslash for database type " + dbType.getDb());
            } else {
                builder.append(ch);
            }
        }
        return builder.toString();
    }
}
