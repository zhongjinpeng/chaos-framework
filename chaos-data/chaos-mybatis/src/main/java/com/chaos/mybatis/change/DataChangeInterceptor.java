package com.chaos.mybatis.change;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.toolkit.Constants;
import com.chaos.core.change.DataChange;
import com.chaos.core.change.DataChangeRecorder;
import com.chaos.core.change.TrackChanges;
import com.chaos.core.sensitive.Sensitive;
import com.chaos.mybatis.crypto.BlindIndex;
import com.chaos.mybatis.crypto.EncryptedStringTypeHandler;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.ibatis.executor.BatchExecutor;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.RowBounds;

/**
 * 记录 {@link TrackChanges} 实体的字段级变更，配合操作日志使用。
 *
 * <p>只在 {@link DataChangeRecorder} 有打开的范围时工作（{@code @OperationLog} 方法内），其他时候直接放行、没有额外查询。
 * 支持 MyBatis-Plus 的 {@code insert}、{@code updateById}、{@code deleteById} 及 {@code deleteByIds}/{@code deleteBatchIds}
 * （含逻辑删除）：</p>
 * <ul>
 *     <li>标注 {@link Sensitive}、使用 {@link EncryptedStringTypeHandler} 加密、或字段名命中敏感关键字的属性，
 *     变更前后的非空值统一掩码为 {@code "******"}，严防解密后的明文进入审计日志；</li>
 *     <li>标注 {@code @TableField(updateStrategy = FieldStrategy.ALWAYS)} 的可空字段被显式置为 {@code null} 时，
 *     完整记录 {@code oldValue -> null} 变更；</li>
 *     <li>技术性盲索引字段（{@link BlindIndex}）、乐观锁版本、逻辑删除标记与审计字段默认忽略。</li>
 * </ul>
 *
 * <p>限制：按条件写入的 {@code update(entity, wrapper)}、{@code delete(wrapper)}、{@code deleteByMap} 及自定义 SQL
 * 不会被捕获（无法在不额外查询的前提下确定受影响行），需要审计的场景请改用按主键的方法或手动调用
 * {@link DataChangeRecorder#record}。BATCH 执行器下 update 在 flush 前无法得知真实影响行数，变更记录按“已执行”尽力记录，
 * 若批量 flush 时实际未命中行（如乐观锁冲突）仍可能留下记录。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Intercepts(@Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class}))
public class DataChangeInterceptor implements Interceptor {

    /**
     * 敏感或加密字段统一脱敏占位符。
     */
    public static final String MASKED_VALUE = "******";

    private static final Set<String> AUDIT_FIELDS = Set.of("createdBy", "createdAt", "updatedBy", "updatedAt",
            "tenantId");

    private static final List<String> SENSITIVE_CONTAINS_KEYWORDS = List.of(
            "password",
            "passwd",
            "token",
            "secret",
            "credential",
            "authorization",
            "privatekey",
            "apikey",
            "smscode",
            "verifycode",
            "verificationcode",
            "authcode",
            "idcard",
            "bankcard",
            "cardno"
    );

    private static final Set<String> SENSITIVE_EXACT_KEYS = Set.of("pwd", "pin", "otp", "cvv", "ssn");

    private static final int MAX_VALUE_LENGTH = 200;

    private final Map<String, Optional<TableInfo>> tables = new ConcurrentHashMap<>();

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        if (!DataChangeRecorder.active()) {
            return invocation.proceed();
        }
        MappedStatement statement = (MappedStatement) invocation.getArgs()[0];
        Object parameter = invocation.getArgs()[1];
        String statementId = statement.getId();
        int dot = statementId.lastIndexOf('.');
        String namespace = statementId.substring(0, dot);
        String method = statementId.substring(dot + 1);
        TableInfo table = tableOf(namespace);
        if (table == null || table.getKeyProperty() == null) {
            return invocation.proceed();
        }
        TrackChanges tracked = table.getEntityType().getAnnotation(TrackChanges.class);
        String entityName = tracked.value().isBlank() ? table.getEntityType().getSimpleName() : tracked.value();
        Set<String> ignored = ignoredFields(table, tracked);
        return switch (method) {
            case "insert" -> {
                Object result = invocation.proceed();
                Object entity = entityOf(parameter);
                if (entity != null) {
                    DataChangeRecorder.record(new DataChange(entityName, id(table, entity), DataChange.Type.CREATE,
                            fields(table, null, entity, ignored, false)));
                }
                yield result;
            }
            case "updateById" -> {
                Object entity = entityOf(parameter);
                Object before = entity == null ? null : selectById(invocation, statement, namespace, keyValue(table, entity));
                Object result = invocation.proceed();
                if (before != null && affected(result)) {
                    List<DataChange.FieldChange> changed = fields(table, before, entity, ignored, true);
                    if (!changed.isEmpty()) {
                        DataChangeRecorder.record(new DataChange(entityName, id(table, entity), DataChange.Type.UPDATE,
                                changed));
                    }
                }
                yield result;
            }
            case "deleteById" -> {
                Object entity = entityOf(parameter);
                Object key = entity != null && table.getEntityType().isInstance(entity) ? keyValue(table, entity)
                        : parameter instanceof Map<?, ?> map ? map.get("id") : parameter;
                Object before = key == null ? null : selectById(invocation, statement, namespace, key);
                Object result = invocation.proceed();
                if (before != null && affected(result)) {
                    DataChangeRecorder.record(new DataChange(entityName, String.valueOf(key), DataChange.Type.DELETE,
                            fields(table, before, null, ignored, false)));
                }
                yield result;
            }
            case "deleteByIds", "deleteBatchIds" -> {
                List<Object> keys = extractBatchKeys(table, parameter);
                List<Object> beforeRows = keys.isEmpty()
                        ? List.of()
                        : selectByIds(invocation, statement, namespace, keys);
                Object result = invocation.proceed();
                if (!beforeRows.isEmpty() && affected(result)) {
                    for (Object beforeRow : beforeRows) {
                        DataChangeRecorder.record(new DataChange(
                                entityName,
                                id(table, beforeRow),
                                DataChange.Type.DELETE,
                                fields(table, beforeRow, null, ignored, false)));
                    }
                }
                yield result;
            }
            default -> invocation.proceed();
        };
    }

    private TableInfo tableOf(String namespace) {
        return tables.computeIfAbsent(namespace, key -> TableInfoHelper.getTableInfos().stream()
                .filter(info -> key.equals(info.getCurrentNamespace()))
                .filter(info -> info.getEntityType().isAnnotationPresent(TrackChanges.class))
                .findFirst()).orElse(null);
    }

    private static Set<String> ignoredFields(TableInfo table, TrackChanges tracked) {
        Set<String> ignored = new HashSet<>(AUDIT_FIELDS);
        ignored.addAll(Arrays.asList(tracked.ignore()));
        for (TableFieldInfo field : table.getFieldList()) {
            Field reflectField = field.getField();
            if (field.isVersion()
                    || field.isLogicDelete()
                    || (reflectField != null && reflectField.isAnnotationPresent(BlindIndex.class))) {
                ignored.add(field.getProperty());
            }
        }
        return ignored;
    }

    private static Object entityOf(Object parameter) {
        if (parameter instanceof Map<?, ?> map) {
            return map.containsKey(Constants.ENTITY) ? map.get(Constants.ENTITY) : null;
        }
        return parameter;
    }

    private static List<Object> extractBatchKeys(TableInfo table, Object parameter) {
        Collection<?> rawItems = resolveBatchCollection(parameter);
        if (rawItems == null || rawItems.isEmpty()) {
            return List.of();
        }
        Set<Object> distinctKeys = new LinkedHashSet<>();
        int limit = DataChangeRecorder.MAX_CHANGES + 1;
        for (Object item : rawItems) {
            if (item == null) {
                continue;
            }
            Object key = table.getEntityType().isInstance(item) ? keyValue(table, item) : item;
            if (key != null) {
                distinctKeys.add(key);
                if (distinctKeys.size() >= limit) {
                    break;
                }
            }
        }
        return distinctKeys.isEmpty() ? List.of() : List.copyOf(distinctKeys);
    }

    private static Collection<?> resolveBatchCollection(Object parameter) {
        if (parameter instanceof Collection<?> collection) {
            return collection;
        }
        if (parameter instanceof Object[] array) {
            return Arrays.asList(array);
        }
        if (parameter instanceof Map<?, ?> map) {
            for (String candidateKey : List.of(Constants.COLL, "collection", "list", "ids")) {
                Object value = map.get(candidateKey);
                if (value instanceof Collection<?> collection) {
                    return collection;
                }
                if (value instanceof Object[] array) {
                    return Arrays.asList(array);
                }
            }
        }
        return null;
    }

    private static Object selectById(Invocation invocation, MappedStatement statement, String namespace, Object key)
            throws Exception {
        String selectId = namespace + ".selectById";
        if (key == null || !statement.getConfiguration().hasStatement(selectId, false)) {
            return null;
        }
        Executor executor = (Executor) invocation.getTarget();
        // 必须绕过一级缓存：同一事务里先查出实体、修改后再 updateById 时，缓存返回的就是被修改过的同一个对象，
        // 会读不到旧值。随后的 update 本来也会清空一级缓存，这里提前清空没有其他影响。
        executor.clearLocalCache();
        List<Object> rows = executor.query(statement.getConfiguration().getMappedStatement(selectId), key,
                RowBounds.DEFAULT, Executor.NO_RESULT_HANDLER);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static List<Object> selectByIds(
            Invocation invocation,
            MappedStatement statement,
            String namespace,
            List<Object> keys) throws Exception {
        String batchSelectId = namespace + ".selectByIds";
        Executor executor = (Executor) invocation.getTarget();
        executor.clearLocalCache();
        if (statement.getConfiguration().hasStatement(batchSelectId, false)) {
            Map<String, Object> paramMap = new HashMap<>(4);
            paramMap.put(Constants.COLL, keys);
            paramMap.put("param1", keys);
            return executor.query(
                    statement.getConfiguration().getMappedStatement(batchSelectId),
                    paramMap,
                    RowBounds.DEFAULT,
                    Executor.NO_RESULT_HANDLER);
        }
        List<Object> rows = new ArrayList<>(keys.size());
        for (Object key : keys) {
            Object single = selectById(invocation, statement, namespace, key);
            if (single != null) {
                rows.add(single);
            }
        }
        return rows;
    }

    /**
     * 比较字段。{@code onlyWritten} 为真时根据字段 {@link FieldStrategy} 判断本次更新是否实际写入该列。
     */
    private static List<DataChange.FieldChange> fields(TableInfo table, Object before, Object after, Set<String> ignored,
            boolean onlyWritten) {
        List<DataChange.FieldChange> changes = new ArrayList<>();
        for (TableFieldInfo field : table.getFieldList()) {
            String property = field.getProperty();
            if (ignored.contains(property)) {
                continue;
            }
            Object oldValue = before == null ? null : table.getPropertyValue(before, property);
            Object newValue = after == null ? null : table.getPropertyValue(after, property);
            if (onlyWritten && !isWrittenOnUpdate(field, newValue)) {
                continue;
            }
            if (before != null && after != null && same(oldValue, newValue)) {
                continue;
            }
            if (oldValue == null && newValue == null) {
                continue;
            }
            boolean sensitive = isSensitiveField(field);
            changes.add(new DataChange.FieldChange(
                    property,
                    formatValue(oldValue, sensitive),
                    formatValue(newValue, sensitive)));
        }
        return changes;
    }

    private static boolean isWrittenOnUpdate(TableFieldInfo field, Object newValue) {
        FieldStrategy strategy = field.getUpdateStrategy();
        if (strategy == FieldStrategy.NEVER) {
            return false;
        }
        if (strategy == FieldStrategy.ALWAYS) {
            return true;
        }
        if (strategy == FieldStrategy.NOT_EMPTY && newValue instanceof CharSequence cs) {
            return !cs.isEmpty();
        }
        return newValue != null;
    }

    private static boolean isSensitiveField(TableFieldInfo field) {
        if (field.getTypeHandler() != null
                && EncryptedStringTypeHandler.class.isAssignableFrom(field.getTypeHandler())) {
            return true;
        }
        Field reflectField = field.getField();
        if (reflectField != null) {
            if (reflectField.isAnnotationPresent(Sensitive.class)) {
                return true;
            }
            TableField tableField = reflectField.getAnnotation(TableField.class);
            if (tableField != null
                    && tableField.typeHandler() != null
                    && EncryptedStringTypeHandler.class.isAssignableFrom(tableField.typeHandler())) {
                return true;
            }
        }
        return isSensitiveFieldName(field.getProperty());
    }

    private static boolean isSensitiveFieldName(String property) {
        if (property == null || property.isBlank()) {
            return false;
        }
        String normalized = property.replace("_", "").replace("-", "").replace(".", "").toLowerCase(Locale.ROOT);
        return SENSITIVE_EXACT_KEYS.contains(normalized)
                || SENSITIVE_CONTAINS_KEYWORDS.stream().anyMatch(normalized::contains);
    }

    private static String formatValue(Object value, boolean sensitive) {
        if (value == null) {
            return null;
        }
        if (sensitive) {
            return MASKED_VALUE;
        }
        return text(value);
    }

    private static boolean same(Object left, Object right) {
        if (left instanceof BigDecimal l && right instanceof BigDecimal r) {
            return l.compareTo(r) == 0;
        }
        return Objects.equals(left, right);
    }

    private static Object keyValue(TableInfo table, Object entity) {
        return table.getPropertyValue(entity, table.getKeyProperty());
    }

    private static String id(TableInfo table, Object entity) {
        Object key = keyValue(table, entity);
        return key == null ? null : String.valueOf(key);
    }

    /**
     * 判断写操作是否影响了数据行。BATCH 执行器在 flush 前返回负数哨兵值
     * {@link BatchExecutor#BATCH_UPDATE_RETURN_VALUE}，真实影响行数未知，按“已影响”尽力记录。
     */
    private static boolean affected(Object result) {
        if (!(result instanceof Integer count)) {
            return true;
        }
        return count > 0 || count == BatchExecutor.BATCH_UPDATE_RETURN_VALUE;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.length() <= MAX_VALUE_LENGTH ? text : text.substring(0, MAX_VALUE_LENGTH) + "…";
    }
}
