package com.chaos.codegen.naming;

/**
 * 数据库标识符与代码类名/字段名映射策略契约。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface NamingStrategy {

    /**
     * 将数据库表名转换为 Java 聚合/实体大驼峰类名（剥离表名前缀）。
     *
     * @param tableName 原始数据库表名
     * @return 大驼峰实体类名（如 {@code OrderItem}）
     */
    String tableToEntityName(String tableName);

    /**
     * 将数据库列名转换为 Java 字段小驼峰名称。
     *
     * @param columnName 原始数据库列名
     * @return 小驼峰字段名（如 {@code buyerId}）
     */
    String columnToFieldName(String columnName);

    /**
     * 将实体名转换为 RESTful URL 资源路径（kebab-case 复数约定）。
     *
     * @param entityName 大驼峰实体名
     * @return REST 路径片段（如 {@code order-items}）
     */
    String entityToRestPath(String entityName);
}
