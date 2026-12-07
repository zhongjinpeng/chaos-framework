package com.chaos.codegen.schema;

import java.util.List;
import java.util.Objects;

/**
 * 数据库表结构元数据模型。
 *
 * @param tableName 原始数据库表名
 * @param entityName 领域聚合/实体类名（大驼峰，不含技术后缀）
 * @param comment 表业务中文名称/注释
 * @param columns 表列集合（按定义顺序）
 * @author Michael
 * @since 1.0.0
 */
public record TableModel(
        String tableName,
        String entityName,
        String comment,
        List<ColumnModel> columns
) {

    public TableModel {
        if (tableName == null || tableName.isBlank()) {
            throw new IllegalArgumentException("tableName must not be blank");
        }
        if (entityName == null || entityName.isBlank()) {
            throw new IllegalArgumentException("entityName must not be blank");
        }
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("columns must not be empty for table " + tableName);
        }
        comment = comment == null || comment.isBlank() ? entityName : comment.strip();
        columns = List.copyOf(columns);
    }

    /**
     * 返回主键列；未显式声明主键时回退至首列。
     *
     * @return 主键列模型
     */
    public ColumnModel primaryKeyColumn() {
        return columns.stream()
                .filter(ColumnModel::primaryKey)
                .findFirst()
                .orElse(columns.get(0));
    }

    /**
     * 是否包含 {@code version} 乐观锁列。
     *
     * @return 存在 {@code version} 列时返回 {@code true}
     */
    public boolean hasVersionColumn() {
        return columns.stream().anyMatch(c -> "version".equalsIgnoreCase(c.columnName()));
    }

    /**
     * 是否包含 {@code tenant_id} 多租户隔离列。
     *
     * @return 存在 {@code tenant_id} 列时返回 {@code true}
     */
    public boolean hasTenantColumn() {
        return columns.stream().anyMatch(c -> "tenant_id".equalsIgnoreCase(c.columnName()));
    }
}
