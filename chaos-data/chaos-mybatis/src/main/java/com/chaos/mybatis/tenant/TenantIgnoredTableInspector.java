package com.chaos.mybatis.tenant;

import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * 找出“实体带租户列、却被忽略列表排除在多租户改写之外”的表。
 *
 * <p>{@code chaos.mybatis.tenant.ignore-table-prefixes} / {@code ignore-tables} 命中的表不会追加 {@code tenant_id}
 * 条件，也不受写入防护。实体上明明声明了租户列却被忽略，通常是前缀配置过宽（例如历史默认值 {@code sys_}），
 * 结果是跨租户读写。本类只负责找出这些表，由自动装配在启动完成后输出告警。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class TenantIgnoredTableInspector {

    private TenantIgnoredTableInspector() {
    }

    /**
     * 检查 MyBatis-Plus 已登记的全部实体表。
     *
     * @param properties MyBatis 配置
     * @return 带租户列却被忽略的表名（小写、去重、按字典序）
     */
    public static List<String> findIgnoredTenantTables(ChaosMybatisProperties properties) {
        return findIgnoredTenantTables(properties, TableInfoHelper.getTableInfos());
    }

    /**
     * 检查给定实体表。
     *
     * @param properties MyBatis 配置
     * @param tableInfos 实体表元数据
     * @return 带租户列却被忽略的表名（小写、去重、按字典序）
     */
    public static List<String> findIgnoredTenantTables(
            ChaosMybatisProperties properties, Collection<TableInfo> tableInfos) {
        ChaosMybatisProperties.Tenant tenant = properties.getTenant();
        if (!tenant.isEnabled() || tableInfos == null
                || (tenant.getIgnoreTablePrefixes().isEmpty() && tenant.getIgnoreTables().isEmpty())) {
            return List.of();
        }
        String tenantColumn = ChaosTenantLineHandler.normalizeTableName(tenant.getColumn()).toLowerCase(Locale.ROOT);
        TreeSet<String> result = new TreeSet<>();
        for (TableInfo tableInfo : tableInfos) {
            if (tableInfo == null || tableInfo.getTableName() == null) {
                continue;
            }
            String table = ChaosTenantLineHandler.normalizeTableName(tableInfo.getTableName()).toLowerCase(Locale.ROOT);
            if (table.isEmpty() || !hasColumn(tableInfo, tenantColumn) || !ignored(tenant, table)) {
                continue;
            }
            result.add(table);
        }
        return new ArrayList<>(result);
    }

    private static boolean hasColumn(TableInfo tableInfo, String tenantColumn) {
        if (tableInfo.getKeyColumn() != null
                && tenantColumn.equals(ChaosTenantLineHandler.normalizeTableName(tableInfo.getKeyColumn())
                        .toLowerCase(Locale.ROOT))) {
            return true;
        }
        return tableInfo.getFieldList() != null && tableInfo.getFieldList().stream()
                .anyMatch(field -> field.getColumn() != null
                        && tenantColumn.equals(ChaosTenantLineHandler.normalizeTableName(field.getColumn())
                                .toLowerCase(Locale.ROOT)));
    }

    private static boolean ignored(ChaosMybatisProperties.Tenant tenant, String table) {
        return tenant.getIgnoreTables().stream()
                        .anyMatch(t -> t != null
                                && table.equals(ChaosTenantLineHandler.normalizeTableName(t).toLowerCase(Locale.ROOT)))
                || tenant.getIgnoreTablePrefixes().stream()
                        .anyMatch(p -> p != null && !p.isBlank()
                                && table.startsWith(p.trim().toLowerCase(Locale.ROOT)));
    }
}
