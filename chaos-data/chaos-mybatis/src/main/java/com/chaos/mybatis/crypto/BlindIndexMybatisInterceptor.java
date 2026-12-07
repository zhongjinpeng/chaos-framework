package com.chaos.mybatis.crypto;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.chaos.core.annotation.Beta;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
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
 * @author Michael
 * @since 1.0.0
 */
@Beta
@Intercepts(@Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class}))
public class BlindIndexMybatisInterceptor implements Interceptor {

    private static final ConcurrentMap<Class<?>, List<BlindIndexBinding>> BINDING_CACHE = new ConcurrentHashMap<>();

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
            populateParameter(parameter, commandType, visited);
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

    private void populateParameter(Object parameter, SqlCommandType commandType, Set<Object> visited) {
        if (parameter == null || !visited.add(parameter)) {
            return;
        }
        if (parameter instanceof Map<?, ?> map) {
            for (Object value : map.values()) {
                populateParameter(value, commandType, visited);
            }
            return;
        }
        if (parameter instanceof Collection<?> collection) {
            for (Object item : collection) {
                populateParameter(item, commandType, visited);
            }
            return;
        }
        if (parameter instanceof Object[] array) {
            for (Object item : array) {
                populateParameter(item, commandType, visited);
            }
            return;
        }
        if (isFrameworkOrScalarType(parameter.getClass())) {
            return;
        }
        populateSingleEntity(parameter, commandType, encryptorSupplier);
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
