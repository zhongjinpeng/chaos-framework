package com.chaos.codegen.schema;

import java.util.Objects;
import java.util.Set;

/**
 * 数据库列元数据模型。
 *
 * @param columnName 原始数据库列名
 * @param fieldName 映射后的 Java 字段名（小驼峰）
 * @param javaType Java 类型简名（如 {@code String}、{@code Long}、{@code BigDecimal}）
 * @param javaImport 需要导入的完整类名（{@code java.lang.*} 为空串）
 * @param primaryKey 是否为主键列
 * @param nullable 是否允许为空
 * @param maxLength 字符最大长度（未知时为 {@code 0}）
 * @param comment 数据库列注释
 * @author Michael
 * @since 1.0.0
 */
public record ColumnModel(
        String columnName,
        String fieldName,
        String javaType,
        String javaImport,
        boolean primaryKey,
        boolean nullable,
        int maxLength,
        String comment
) {

    private static final Set<String> INFRASTRUCTURE_COLUMNS = Set.of(
            "created_at", "updated_at", "created_by", "updated_by", "deleted", "version", "tenant_id"
    );

    public ColumnModel {
        Objects.requireNonNull(columnName, "columnName must not be null");
        Objects.requireNonNull(fieldName, "fieldName must not be null");
        Objects.requireNonNull(javaType, "javaType must not be null");
        javaImport = javaImport == null ? "" : javaImport.strip();
        comment = comment == null || comment.isBlank() ? fieldName : comment.strip();
    }

    /**
     * 是否为框架统一维护的审计/租户/乐观锁/逻辑删除基础列。
     *
     * @return 基础列返回 {@code true}
     */
    public boolean isFrameworkManagedColumn() {
        return INFRASTRUCTURE_COLUMNS.contains(columnName.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * 是否为业务输入可变字段（非主键且非框架自动填充列）。
     *
     * @return 业务可写字段返回 {@code true}
     */
    public boolean isBusinessEditable() {
        return !primaryKey && !isFrameworkManagedColumn();
    }
}
