package com.chaos.core.sql;

import java.util.Locale;

/**
 * 框架自有表支持的数据库，按 {@code DatabaseMetaData#getDatabaseProductName()} 识别。
 *
 * @author Michael
 * @since 4.4.0
 */
public enum DatabaseType {

    /** MySQL。 */
    MYSQL,
    /** MariaDB。 */
    MARIADB,
    /** PostgreSQL。 */
    POSTGRESQL,
    /** H2，用于开发与测试。 */
    H2,
    /** 其它数据库，或暂时无法识别。 */
    UNKNOWN;

    /**
     * 按产品名识别。
     *
     * @param productName 数据库产品名，可以为 {@code null}
     * @return 数据库类型，无法识别时为 {@link #UNKNOWN}
     */
    public static DatabaseType of(String productName) {
        String product = productName == null ? "" : productName.toLowerCase(Locale.ROOT);
        if (product.contains("mariadb")) {
            return MARIADB;
        }
        if (product.contains("mysql")) {
            return MYSQL;
        }
        if (product.contains("postgres")) {
            return POSTGRESQL;
        }
        return product.contains("h2") ? H2 : UNKNOWN;
    }
}
