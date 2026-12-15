package com.chaos.mybatis.support;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.ibatis.mapping.MappedStatement;

/**
 * 解析 MyBatis-Plus {@code UpdateWrapper} / {@code LambdaUpdateWrapper} 的 SET 子句片段。
 *
 * <p>供需要在执行前检查"某列被 SET 成什么值"的拦截器复用（盲索引同步、租户列校验）。</p>
 *
 * @author Michael
 * @since 3.0.0
 */
public final class UpdateWrapperSets {

    /**
     * MyBatis-Plus {@code set(column, val[, mapping])} 生成的片段：{@code 列=#{别名.paramNameValuePairs.MPGENVALn[,映射]}}。
     */
    private static final Pattern SET_PARAM_FRAGMENT = Pattern.compile(
            "^[^=]+=\\s*#\\{\\w+\\.paramNameValuePairs\\.(MPGENVAL\\d+)(?:,[^}]*)?}\\s*$");

    private UpdateWrapperSets() {
    }

    /**
     * 按顶层逗号拆分 SET 子句，忽略 {@code #{...}}、括号与引号内部的逗号。
     *
     * @param sqlSet wrapper 的 SET 子句
     * @return 片段列表
     */
    public static List<String> splitFragments(String sqlSet) {
        List<String> fragments = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < sqlSet.length(); i++) {
            char c = sqlSet.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            switch (c) {
                case '\'', '"', '`' -> quote = c;
                case '(', '{', '[' -> depth++;
                case ')', '}', ']' -> depth = Math.max(0, depth - 1);
                case ',' -> {
                    if (depth == 0) {
                        fragments.add(sqlSet.substring(start, i).trim());
                        start = i + 1;
                    }
                }
                default -> {
                }
            }
        }
        fragments.add(sqlSet.substring(start).trim());
        return fragments;
    }

    /**
     * 返回 SET 片段左侧被赋值的规范化列名；片段不是 {@code 列 = 表达式} 形式时返回 {@code null}。
     *
     * @param fragment SET 片段
     * @return 规范化列名
     */
    public static String assignedColumn(String fragment) {
        int eq = fragment.indexOf('=');
        if (eq <= 0) {
            return null;
        }
        String left = fragment.substring(0, eq).trim();
        if (left.isEmpty() || left.chars().anyMatch(Character::isWhitespace)) {
            return null;
        }
        return normalizeColumn(left);
    }

    /**
     * 返回 {@code wrapper.set(column, value)} 片段绑定的参数名（{@code MPGENVALn}）；其他写法（{@code setSql}、
     * {@code setIncrBy} 等）返回空。
     *
     * @param fragment SET 片段
     * @return 参数名
     */
    public static Optional<String> parameterName(String fragment) {
        Matcher matcher = SET_PARAM_FRAGMENT.matcher(fragment);
        return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /**
     * 规范化列名：去掉表别名、反引号、双引号、方括号并转小写。
     *
     * @param column 列名
     * @return 规范化列名
     */
    public static String normalizeColumn(String column) {
        String cleaned = column.trim();
        int dot = cleaned.lastIndexOf('.');
        if (dot >= 0 && dot < cleaned.length() - 1) {
            cleaned = cleaned.substring(dot + 1);
        }
        return cleaned.replace("`", "").replace("\"", "").replace("[", "").replace("]", "")
                .trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 解析 wrapper 更新对应的表信息：优先取 wrapper 的实体类型，其次按 Mapper 命名空间查找。
     *
     * @param statement 映射语句
     * @param wrapper 更新 wrapper
     * @return 表信息，无法确定时返回 {@code null}
     */
    public static TableInfo resolveTableInfo(MappedStatement statement, AbstractWrapper<?, ?, ?> wrapper) {
        Class<?> entityClass = wrapper.getEntityClass();
        if (entityClass == null && wrapper.getEntity() != null) {
            entityClass = wrapper.getEntity().getClass();
        }
        if (entityClass != null) {
            TableInfo info = TableInfoHelper.getTableInfo(entityClass);
            if (info != null) {
                return info;
            }
        }
        String id = statement.getId();
        int lastDot = id.lastIndexOf('.');
        if (lastDot <= 0) {
            return null;
        }
        String namespace = id.substring(0, lastDot);
        for (TableInfo info : TableInfoHelper.getTableInfos()) {
            if (namespace.equals(info.getCurrentNamespace())) {
                return info;
            }
        }
        return null;
    }

    /**
     * 返回实体属性对应的列名（含主键）。
     *
     * @param tableInfo 表信息
     * @param property 属性名
     * @return 列名，不存在时返回 {@code null}
     */
    public static String columnOf(TableInfo tableInfo, String property) {
        if (property.equals(tableInfo.getKeyProperty())) {
            return tableInfo.getKeyColumn();
        }
        for (TableFieldInfo fieldInfo : tableInfo.getFieldList()) {
            if (fieldInfo.getProperty().equals(property)) {
                return fieldInfo.getColumn();
            }
        }
        return null;
    }
}
