package com.chaos.mybatis.datascope;

import com.chaos.core.context.RequestContext;
import com.chaos.mybatis.config.ChaosMybatisProperties;
import com.chaos.mybatis.config.ChaosMybatisProperties.ScopeMapping;
import com.chaos.mybatis.config.ChaosMybatisProperties.StandardProvider;
import com.chaos.mybatis.config.ChaosMybatisProperties.StandardScopeType;
import com.chaos.security.api.access.AccessSubject;
import com.chaos.security.api.datascope.DataScopeRequest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 开箱即用的配置化/角色与主体属性驱动标准数据权限提供者。
 *
 * <p>支持四类标准企业级数据范围：</p>
 * <ul>
 *     <li>{@code ALL}：当前租户全量数据（不追加部门或本人过滤，由 {@link DataScopeCondition#all()} 显式放行）；</li>
 *     <li>{@code DEPT_IN}：本部门及授权子部门集合（读取主体属性 {@code deptIds} 构造 {@code IN} 条件）；</li>
 *     <li>{@code DEPT}：本部门数据（读取主体属性 {@code deptId} 构造 {@code EQ} 条件）；</li>
 *     <li>{@code SELF}：仅本人数据（读取 {@code subject.userId()} 或 {@link RequestContext#userId()} 构造 {@code EQ} 条件）。</li>
 * </ul>
 *
 * <p>当所需身份或部门属性缺失时返回 {@link Optional#empty()}，交由外层 {@link ChaosDataPermissionHandler}
 * 默认执行 {@code 1 = 0} 拒绝策略（Fail-Closed）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class StandardDataScopeProvider implements DataScopeProvider {

    private final StandardProvider config;

    /**
     * 使用默认标准配置创建数据权限提供者。
     */
    public StandardDataScopeProvider() {
        this(new StandardProvider());
    }

    /**
     * 使用指定标准配置创建数据权限提供者。
     *
     * @param config 标准数据权限配置
     */
    public StandardDataScopeProvider(StandardProvider config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
    }

    @Override
    public Optional<DataScopeCondition> condition(String scope) {
        return condition(DataScopeRequest.of(scope));
    }

    @Override
    public Optional<DataScopeCondition> condition(DataScopeRequest request) {
        if (request == null || request.scope().isBlank()) {
            return Optional.empty();
        }
        AccessSubject subject = request.subject();
        if (hasAllScopeRole(subject)) {
            return Optional.of(DataScopeCondition.all());
        }
        ScopeMapping mapping = findScopeMapping(request.scope());
        Optional<StandardScopeType> resolvedType = resolveScopeType(request.scope(), mapping, subject);
        if (resolvedType.isEmpty()) {
            return Optional.empty();
        }
        String alias = mapping == null ? "" : mapping.getTableAlias();
        return switch (resolvedType.get()) {
            case ALL -> Optional.of(DataScopeCondition.all());
            case SELF -> buildSelfCondition(subject, alias, resolveSelfColumn(mapping));
            case DEPT -> buildDeptCondition(subject, alias, resolveDeptColumn(mapping));
            case DEPT_IN -> buildDeptInCondition(subject, alias, resolveDeptColumn(mapping));
        };
    }

    private boolean hasAllScopeRole(AccessSubject subject) {
        if (subject == null || subject.roles().isEmpty() || config.getAllScopeRoles().isEmpty()) {
            return false;
        }
        for (String role : subject.roles()) {
            if (config.getAllScopeRoles().contains(role)) {
                return true;
            }
        }
        return false;
    }

    private ScopeMapping findScopeMapping(String scope) {
        Map<String, ScopeMapping> mappings = config.getScopes();
        if (mappings.isEmpty()) {
            return null;
        }
        ScopeMapping exact = mappings.get(scope);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, ScopeMapping> entry : mappings.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(scope)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private Optional<StandardScopeType> resolveScopeType(
            String rawScope,
            ScopeMapping mapping,
            AccessSubject subject) {
        if (mapping != null && mapping.getType() != null) {
            return Optional.of(mapping.getType());
        }
        Optional<StandardScopeType> explicit = parseScopeType(rawScope);
        if (explicit.isPresent()) {
            return explicit;
        }
        Optional<StandardScopeType> fromAttribute = resolveFromSubjectAttribute(subject);
        if (fromAttribute.isPresent()) {
            return fromAttribute;
        }
        Optional<StandardScopeType> fromRoles = resolveFromSubjectRoles(subject);
        if (fromRoles.isPresent()) {
            return fromRoles;
        }
        return Optional.ofNullable(config.getDefaultScopeType());
    }

    private Optional<StandardScopeType> resolveFromSubjectAttribute(AccessSubject subject) {
        if (subject == null || subject.attributes().isEmpty()) {
            return Optional.empty();
        }
        Object raw = attributeValue(subject.attributes(), config.getDataScopeAttribute(), "data_scope");
        if (raw == null) {
            return Optional.empty();
        }
        if (raw instanceof StandardScopeType scopeType) {
            return Optional.of(scopeType);
        }
        return parseScopeType(String.valueOf(raw));
    }

    private Optional<StandardScopeType> resolveFromSubjectRoles(AccessSubject subject) {
        if (subject == null || subject.roles().isEmpty() || config.getRoleScopes().isEmpty()) {
            return Optional.empty();
        }
        StandardScopeType widest = null;
        for (String role : subject.roles()) {
            StandardScopeType matched = config.getRoleScopes().get(role);
            if (matched != null && (widest == null || matched.ordinal() > widest.ordinal())) {
                widest = matched;
            }
        }
        return Optional.ofNullable(widest);
    }

    private static Optional<StandardScopeType> parseScopeType(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String normalized = token.trim().replace('-', '_').toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "ALL" -> Optional.of(StandardScopeType.ALL);
            case "SELF", "OWNER", "MINE", "USER" -> Optional.of(StandardScopeType.SELF);
            case "DEPT", "DEPARTMENT" -> Optional.of(StandardScopeType.DEPT);
            case "DEPT_IN", "DEPT_AND_CHILD", "DEPTS" -> Optional.of(StandardScopeType.DEPT_IN);
            default -> Optional.empty();
        };
    }

    private Optional<DataScopeCondition> buildSelfCondition(AccessSubject subject, String alias, String column) {
        String userId = subject == null ? "" : subject.userId();
        if (userId.isBlank()) {
            String fallback = RequestContext.userId();
            userId = fallback == null ? "" : fallback.trim();
        }
        if (userId.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new DataScopeCondition(List.of(DataScopeCondition.Rule.eq(alias, column, userId))));
    }

    private Optional<DataScopeCondition> buildDeptCondition(AccessSubject subject, String alias, String column) {
        if (subject == null || subject.attributes().isEmpty()) {
            return Optional.empty();
        }
        Object raw = attributeValue(subject.attributes(), config.getDeptIdAttribute(), "dept_id");
        String deptId = raw == null ? "" : String.valueOf(raw).trim();
        if (deptId.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new DataScopeCondition(List.of(DataScopeCondition.Rule.eq(alias, column, deptId))));
    }

    private Optional<DataScopeCondition> buildDeptInCondition(AccessSubject subject, String alias, String column) {
        if (subject == null || subject.attributes().isEmpty()) {
            return Optional.empty();
        }
        Object rawList = attributeValue(subject.attributes(), config.getDeptIdsAttribute(), "dept_ids");
        List<String> deptIds = toValueList(rawList);
        if (deptIds.isEmpty()) {
            Object singleDept = attributeValue(subject.attributes(), config.getDeptIdAttribute(), "dept_id");
            deptIds = toValueList(singleDept);
        }
        if (deptIds.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new DataScopeCondition(List.of(DataScopeCondition.Rule.in(alias, column, deptIds))));
    }

    private String resolveSelfColumn(ScopeMapping mapping) {
        if (mapping != null && !mapping.getSelfColumn().isEmpty()) {
            return mapping.getSelfColumn();
        }
        return config.getSelfColumn();
    }

    private String resolveDeptColumn(ScopeMapping mapping) {
        if (mapping != null && !mapping.getDeptColumn().isEmpty()) {
            return mapping.getDeptColumn();
        }
        return config.getDeptColumn();
    }

    private static Object attributeValue(Map<String, Object> attributes, String primaryKey, String fallbackKey) {
        Object val = attributes.get(primaryKey);
        if (val != null) {
            return val;
        }
        return attributes.get(fallbackKey);
    }

    private static List<String> toValueList(Object raw) {
        if (raw == null) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        if (raw instanceof Collection<?> collection) {
            for (Object element : collection) {
                addTrimmed(values, element);
            }
        } else if (raw instanceof Object[] array) {
            for (Object element : array) {
                addTrimmed(values, element);
            }
        } else {
            String text = String.valueOf(raw);
            for (String part : text.split(",")) {
                addTrimmed(values, part);
            }
        }
        return values;
    }

    private static void addTrimmed(List<String> target, Object item) {
        if (item == null) {
            return;
        }
        String trimmed = String.valueOf(item).trim();
        if (!trimmed.isEmpty()) {
            target.add(trimmed);
        }
    }
}
