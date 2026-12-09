package com.chaos.mybatis.crypto;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.update.Update;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.chaos.core.annotation.Beta;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;

/**
 * 自动填充实体 {@link BlindIndex} 字段的 MyBatis {@link Executor} 拦截器。
 *
 * <p>在 {@code Executor.update} 生成 {@code BoundSql} 之前把源明文字段的 HMAC-SHA256 盲索引写入目标字段，
 * 确保 MyBatis-Plus 动态生成的 {@code INSERT} 与 {@code UPDATE} 语句无需额外配置 {@code @TableField(fill = ...)}
 * 即可自动将盲索引持久化落库。</p>
 *
 * <p>对 {@code UpdateWrapper} / {@code LambdaUpdateWrapper} 形式的更新（{@code update(entity, wrapper)}），
 * 会解析 wrapper 中针对盲索引源字段的 {@code set} 片段，按其参数值重算盲索引并追加到 SET 子句；
 * 源字段值是密文时先解密再计算。若源字段通过无法识别取值的 {@code setSql}、{@code setIncrBy} 等方式更新，
 * 盲索引无法同步，拦截器直接拒绝执行该 SQL，而不是静默写出与密文不一致的索引。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@Intercepts(@Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class}))
public class BlindIndexMybatisInterceptor implements Interceptor {

    private static final ConcurrentMap<Class<?>, List<BlindIndexBinding>> BINDING_CACHE = new ConcurrentHashMap<>();

    /**
     * MyBatis-Plus {@code set(column, val[, mapping])} 生成的片段：{@code 列=#{别名.paramNameValuePairs.MPGENVALn[,映射]}}。
     */
    private static final Pattern SET_PARAM_FRAGMENT = Pattern.compile(
            "^[^=]+=\\s*#\\{\\w+\\.paramNameValuePairs\\.(MPGENVAL\\d+)(?:,[^}]*)?}\\s*$");

    private final Supplier<FieldEncryptor> encryptorSupplier;

    /**
     * 使用全局安装的 {@link FieldEncryptors#current()} 创建盲索引拦截器。
     */
    public BlindIndexMybatisInterceptor() {
        this(FieldEncryptors::current);
    }

    /**
     * 使用固定 {@link FieldEncryptor} 实例创建盲索引拦截器。
     *
     * @param encryptor 字段加密器
     */
    public BlindIndexMybatisInterceptor(FieldEncryptor encryptor) {
        this(() -> Objects.requireNonNull(encryptor, "encryptor must not be null"));
    }

    /**
     * 使用加密器延迟获取函数创建盲索引拦截器。
     *
     * @param encryptorSupplier 字段加密器提供函数
     */
    public BlindIndexMybatisInterceptor(Supplier<FieldEncryptor> encryptorSupplier) {
        this.encryptorSupplier = Objects.requireNonNull(encryptorSupplier, "encryptorSupplier must not be null");
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        MappedStatement statement = (MappedStatement) invocation.getArgs()[0];
        SqlCommandType commandType = statement.getSqlCommandType();
        if (commandType == SqlCommandType.INSERT || commandType == SqlCommandType.UPDATE) {
            Object parameter = invocation.getArgs()[1];
            Set<Object> visited = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            populateParameter(statement, parameter, commandType, visited);
        }
        return invocation.proceed();
    }

    /**
     * 对单个实体对象按 {@link BlindIndex} 元数据计算并回填盲索引。
     *
     * @param entity 实体对象
     * @param encryptor 字段加密器
     */
    public static void populateEntity(Object entity, FieldEncryptor encryptor) {
        if (entity == null) {
            return;
        }
        Objects.requireNonNull(encryptor, "encryptor must not be null");
        populateSingleEntity(entity, SqlCommandType.INSERT, () -> encryptor);
    }

    private void populateParameter(
            MappedStatement statement, Object parameter, SqlCommandType commandType, Set<Object> visited) {
        if (parameter == null || !visited.add(parameter)) {
            return;
        }
        if (commandType == SqlCommandType.UPDATE
                && parameter instanceof AbstractWrapper<?, ?, ?> wrapper
                && parameter instanceof Update<?, ?>) {
            populateUpdateWrapper(statement, wrapper);
            return;
        }
        if (parameter instanceof Map<?, ?> map) {
            for (Object value : map.values()) {
                populateParameter(statement, value, commandType, visited);
            }
            return;
        }
        if (parameter instanceof Collection<?> collection) {
            for (Object item : collection) {
                populateParameter(statement, item, commandType, visited);
            }
            return;
        }
        if (parameter instanceof Object[] array) {
            for (Object item : array) {
                populateParameter(statement, item, commandType, visited);
            }
            return;
        }
        if (isFrameworkOrScalarType(parameter.getClass())) {
            return;
        }
        populateSingleEntity(parameter, commandType, encryptorSupplier);
    }

    private void populateUpdateWrapper(MappedStatement statement, AbstractWrapper<?, ?, ?> wrapper) {
        String sqlSet = ((Update<?, ?>) wrapper).getSqlSet();
        if (sqlSet == null || sqlSet.isBlank()) {
            return;
        }
        TableInfo tableInfo = resolveTableInfo(statement, wrapper);
        if (tableInfo == null) {
            return;
        }
        List<BlindIndexBinding> bindings = BINDING_CACHE.computeIfAbsent(
                tableInfo.getEntityType(),
                BlindIndexMybatisInterceptor::inspectBindings);
        if (bindings.isEmpty()) {
            return;
        }
        List<String> fragments = splitSetFragments(sqlSet);
        Set<String> assignedColumns = new HashSet<>();
        for (String fragment : fragments) {
            String column = assignedColumn(fragment);
            if (column != null) {
                assignedColumns.add(column);
            }
        }
        for (BlindIndexBinding binding : bindings) {
            String sourceColumn = columnOf(tableInfo, binding.sourceField().getName());
            String targetColumn = columnOf(tableInfo, binding.targetField().getName());
            if (sourceColumn == null || targetColumn == null
                    || !assignedColumns.contains(normalizeColumn(sourceColumn))
                    || assignedColumns.contains(normalizeColumn(targetColumn))) {
                // 源字段未被 SET，或业务已显式 SET 盲索引列（含同一 wrapper 重复执行时本拦截器追加的片段）。
                continue;
            }
            Object sourceValue = null;
            for (String fragment : fragments) {
                if (!normalizeColumn(sourceColumn).equals(assignedColumn(fragment))) {
                    continue;
                }
                Matcher matcher = SET_PARAM_FRAGMENT.matcher(fragment);
                if (!matcher.matches()) {
                    throw unsupportedWrapperUpdate(tableInfo, binding, fragment);
                }
                sourceValue = wrapper.getParamNameValuePairs().get(matcher.group(1));
            }
            String blindIndex = sourceValue == null ? null : blindIndexOfWrapperValue(String.valueOf(sourceValue));
            ((Update<?, ?>) wrapper).setSql(true, targetColumn + " = {0}", blindIndex);
        }
    }

    private String blindIndexOfWrapperValue(String value) {
        FieldEncryptor encryptor = encryptorSupplier.get();
        String plaintext = value;
        try {
            // 业务可能先自行加密再 set 到 wrapper：能用当前密钥解密的值按解密后的明文计算盲索引。
            String decrypted = encryptor.decrypt(value);
            if (decrypted != null) {
                plaintext = decrypted;
            }
        } catch (RuntimeException notCiphertext) {
            plaintext = value;
        }
        return encryptor.blindIndex(plaintext);
    }

    private static IllegalStateException unsupportedWrapperUpdate(
            TableInfo tableInfo, BlindIndexBinding binding, String fragment) {
        return new IllegalStateException(
                "Cannot keep @BlindIndex field " + tableInfo.getEntityType().getName() + "."
                        + binding.targetField().getName() + " consistent: source field '"
                        + binding.sourceField().getName() + "' is updated by an unsupported wrapper SET fragment ["
                        + fragment + "]. Use wrapper.set(column, value) or update the entity instead of "
                        + "setSql/setIncrBy/setDecrBy for blind-indexed fields");
    }

    private static TableInfo resolveTableInfo(MappedStatement statement, AbstractWrapper<?, ?, ?> wrapper) {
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

    private static String columnOf(TableInfo tableInfo, String property) {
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

    /**
     * 返回 SET 片段左侧被赋值的规范化列名；片段不是 {@code 列 = 表达式} 形式时返回 {@code null}。
     */
    private static String assignedColumn(String fragment) {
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

    private static String normalizeColumn(String column) {
        String cleaned = column.trim();
        int dot = cleaned.lastIndexOf('.');
        if (dot >= 0 && dot < cleaned.length() - 1) {
            cleaned = cleaned.substring(dot + 1);
        }
        return cleaned.replace("`", "").replace("\"", "").replace("[", "").replace("]", "")
                .trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 按顶层逗号拆分 SET 子句，忽略 {@code #{...}}、括号与引号内部的逗号。
     */
    private static List<String> splitSetFragments(String sqlSet) {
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

    private static void populateSingleEntity(
            Object entity,
            SqlCommandType commandType,
            Supplier<FieldEncryptor> encryptorSupplier) {
        List<BlindIndexBinding> bindings = BINDING_CACHE.computeIfAbsent(
                entity.getClass(),
                BlindIndexMybatisInterceptor::inspectBindings);
        if (bindings.isEmpty()) {
            return;
        }
        FieldEncryptor encryptor = encryptorSupplier.get();
        for (BlindIndexBinding binding : bindings) {
            try {
                Object sourceVal = binding.sourceField().get(entity);
                if (sourceVal != null) {
                    String blindIndex = encryptor.blindIndex(String.valueOf(sourceVal));
                    binding.targetField().set(entity, blindIndex);
                } else if (commandType == SqlCommandType.INSERT || binding.clearOnNullUpdate()) {
                    binding.targetField().set(entity, null);
                }
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException(
                        "Failed to populate @BlindIndex field " + binding.targetField().getName()
                                + " on " + entity.getClass().getName(),
                        ex);
            }
        }
    }

    private static List<BlindIndexBinding> inspectBindings(Class<?> entityClass) {
        List<Field> allFields = collectFields(entityClass);
        List<BlindIndexBinding> bindings = new ArrayList<>();
        for (Field field : allFields) {
            BlindIndex annotation = field.getAnnotation(BlindIndex.class);
            if (annotation == null) {
                continue;
            }
            if (field.getType() != String.class) {
                throw new IllegalStateException(
                        "@BlindIndex field " + entityClass.getName() + "." + field.getName()
                                + " must be of type java.lang.String");
            }
            String sourceName = annotation.sourceField() == null ? "" : annotation.sourceField().trim();
            if (sourceName.isEmpty()) {
                throw new IllegalStateException(
                        "@BlindIndex sourceField must not be blank on "
                                + entityClass.getName() + "." + field.getName());
            }
            Field sourceField = findField(allFields, sourceName);
            if (sourceField == null) {
                throw new IllegalStateException(
                        "@BlindIndex sourceField '" + sourceName + "' not found on " + entityClass.getName());
            }
            field.setAccessible(true);
            sourceField.setAccessible(true);
            TableField sourceTableField = sourceField.getAnnotation(TableField.class);
            boolean clearOnNullUpdate = sourceTableField != null
                    && sourceTableField.updateStrategy() == FieldStrategy.ALWAYS;
            bindings.add(new BlindIndexBinding(field, sourceField, clearOnNullUpdate));
        }
        return bindings.isEmpty() ? List.of() : List.copyOf(bindings);
    }

    private static List<Field> collectFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                    fields.add(field);
                }
            }
        }
        return fields;
    }

    private static Field findField(List<Field> fields, String name) {
        for (Field field : fields) {
            if (field.getName().equals(name)) {
                return field;
            }
        }
        return null;
    }

    private static boolean isFrameworkOrScalarType(Class<?> clazz) {
        if (clazz.isPrimitive() || clazz.isEnum() || clazz.isArray()) {
            return true;
        }
        String name = clazz.getName();
        return name.startsWith("java.")
                || name.startsWith("javax.")
                || name.startsWith("jakarta.")
                || name.startsWith("org.apache.ibatis.")
                || name.startsWith("com.baomidou.mybatisplus.");
    }

    private record BlindIndexBinding(Field targetField, Field sourceField, boolean clearOnNullUpdate) {
    }
}
