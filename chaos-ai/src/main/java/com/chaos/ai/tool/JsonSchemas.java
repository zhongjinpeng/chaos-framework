package com.chaos.ai.tool;

import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 由 Java 类型生成 JSON Schema（模型工具定义使用的子集）。支持基本类型、字符串、枚举、日期时间、集合、数组、Map、
 * record 与普通类（非静态字段）。字段说明与是否必填由 {@link AiField} 声明。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class JsonSchemas {

    private static final int MAX_DEPTH = 5;

    private JsonSchemas() {
    }

    /**
     * 宽松 Schema：只有基本类型字段必填。
     */
    public static Map<String, Object> of(Type type) {
        return of(type, 0, false);
    }

    /**
     * 同 {@link #of(Type)}，但结构体字段默认全部必填：{@link Optional} 与带 {@link AiField#required()} 为 false 的字段
     * 允许为 {@code null}，并禁止额外字段，满足厂商严格模式的要求。
     */
    public static Map<String, Object> strictOf(Type type) {
        return of(type, 0, true);
    }

    /**
     * Schema 是否满足严格模式：每个 object 都列出字段且禁止额外字段。含 {@code Map}、{@code Object} 或嵌套超过
     * 5 层（例如自引用类型）时不满足。
     */
    public static boolean isStrict(Map<String, Object> schema) {
        if ("object".equals(schema.get("type"))
                && !(schema.containsKey("properties") && Boolean.FALSE.equals(schema.get("additionalProperties")))) {
            return false;
        }
        return schema.values().stream().allMatch(JsonSchemas::isStrictValue);
    }

    @SuppressWarnings("unchecked")
    private static boolean isStrictValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            return map.containsKey("type") && map.get("type") instanceof String || map.containsKey("anyOf")
                    ? isStrict((Map<String, Object>) map)
                    : map.values().stream().allMatch(JsonSchemas::isStrictValue);
        }
        return !(value instanceof List<?> list) || list.stream().allMatch(JsonSchemas::isStrictValue);
    }

    private static Map<String, Object> of(Type type, int depth, boolean strict) {
        if (depth > MAX_DEPTH) {
            return ordered("type", "object");
        }
        if (type instanceof ParameterizedType parameterized) {
            Class<?> raw = (Class<?>) parameterized.getRawType();
            Type[] arguments = parameterized.getActualTypeArguments();
            if (Collection.class.isAssignableFrom(raw)) {
                return array(of(arguments[0], depth + 1, strict));
            }
            if (Optional.class.equals(raw)) {
                return strict ? nullable(of(arguments[0], depth, true)) : of(arguments[0], depth, false);
            }
            if (Map.class.isAssignableFrom(raw)) {
                return ordered("type", "object", "additionalProperties", of(arguments[1], depth + 1, strict));
            }
            return of(raw, depth, strict);
        }
        if (type instanceof GenericArrayType array) {
            return array(of(array.getGenericComponentType(), depth + 1, strict));
        }
        if (!(type instanceof Class<?> clazz)) {
            return ordered("type", "string");
        }
        if (clazz == String.class || clazz == char.class || clazz == Character.class
                || CharSequence.class.isAssignableFrom(clazz) || clazz == UUID.class) {
            return ordered("type", "string");
        }
        if (clazz == boolean.class || clazz == Boolean.class) {
            return ordered("type", "boolean");
        }
        if (clazz == int.class || clazz == long.class || clazz == short.class || clazz == byte.class
                || clazz == Integer.class || clazz == Long.class || clazz == Short.class || clazz == Byte.class
                || clazz == BigInteger.class) {
            return ordered("type", "integer");
        }
        if (clazz == double.class || clazz == float.class || clazz == Double.class || clazz == Float.class
                || clazz == BigDecimal.class) {
            return ordered("type", "number");
        }
        if (clazz.isEnum()) {
            return ordered("type", "string", "enum",
                    Arrays.stream(clazz.getEnumConstants()).map(value -> ((Enum<?>) value).name()).toList());
        }
        if (clazz == LocalDate.class) {
            return ordered("type", "string", "format", "date");
        }
        if (clazz == LocalTime.class) {
            return ordered("type", "string", "format", "time");
        }
        if (clazz == LocalDateTime.class || clazz == Instant.class || clazz == OffsetDateTime.class
                || clazz == ZonedDateTime.class) {
            return ordered("type", "string", "format", "date-time");
        }
        if (clazz.isArray()) {
            return array(of(clazz.getComponentType(), depth + 1, strict));
        }
        if (Collection.class.isAssignableFrom(clazz)) {
            return array(ordered("type", "string"));
        }
        if (Map.class.isAssignableFrom(clazz)) {
            return ordered("type", "object");
        }
        return object(clazz, depth, strict);
    }

    private static Map<String, Object> ordered(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static Map<String, Object> array(Map<String, Object> items) {
        return ordered("type", "array", "items", items);
    }

    private static Map<String, Object> nullable(Map<String, Object> schema) {
        return schema.containsKey("anyOf") ? schema : ordered("anyOf", List.of(schema, ordered("type", "null")));
    }

    private static Map<String, Object> object(Class<?> clazz, int depth, boolean strict) {
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        if (clazz.isRecord()) {
            for (RecordComponent component : clazz.getRecordComponents()) {
                property(properties, required, component.getName(), component.getGenericType(), component.getType(),
                        component.getAnnotation(AiField.class), depth, strict);
            }
        } else {
            for (Class<?> current = clazz; current != null && current != Object.class;
                 current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    int modifiers = field.getModifiers();
                    if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers) || field.isSynthetic()
                            || properties.containsKey(field.getName())) {
                        continue;
                    }
                    property(properties, strict ? required : new ArrayList<>(), field.getName(),
                            field.getGenericType(), field.getType(), field.getAnnotation(AiField.class), depth, strict);
                }
            }
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        if (strict && properties.isEmpty()) {
            return schema;
        }
        schema.put("properties", properties);
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        if (strict) {
            schema.put("additionalProperties", false);
        }
        return schema;
    }

    private static void property(Map<String, Object> properties, List<String> required, String name, Type type,
                                 Class<?> rawType, AiField annotation, int depth, boolean strict) {
        Map<String, Object> schema = of(type, depth + 1, strict);
        if (strict && annotation != null && !annotation.required() && !rawType.isPrimitive()) {
            schema = nullable(schema);
        }
        if (annotation != null && !annotation.description().isBlank()) {
            schema = new LinkedHashMap<>(schema);
            schema.put("description", annotation.description());
        }
        properties.put(name, schema);
        if (strict || rawType.isPrimitive()) {
            required.add(name);
        }
    }
}
