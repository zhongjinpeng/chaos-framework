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
 * record 与普通类（非静态字段）。
 *
 * @author Michael
 * @since 4.1.0
 */
final class JsonSchemas {

    private static final int MAX_DEPTH = 5;

    private JsonSchemas() {
    }

    static Map<String, Object> of(Type type) {
        return of(type, 0);
    }

    private static Map<String, Object> of(Type type, int depth) {
        if (depth > MAX_DEPTH) {
            return ordered("type", "object");
        }
        if (type instanceof ParameterizedType parameterized) {
            Class<?> raw = (Class<?>) parameterized.getRawType();
            Type[] arguments = parameterized.getActualTypeArguments();
            if (Collection.class.isAssignableFrom(raw)) {
                return array(of(arguments[0], depth + 1));
            }
            if (Optional.class.equals(raw)) {
                return of(arguments[0], depth);
            }
            if (Map.class.isAssignableFrom(raw)) {
                return ordered("type", "object", "additionalProperties", of(arguments[1], depth + 1));
            }
            return of(raw, depth);
        }
        if (type instanceof GenericArrayType array) {
            return array(of(array.getGenericComponentType(), depth + 1));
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
            return array(of(clazz.getComponentType(), depth + 1));
        }
        if (Collection.class.isAssignableFrom(clazz)) {
            return array(ordered("type", "string"));
        }
        if (Map.class.isAssignableFrom(clazz)) {
            return ordered("type", "object");
        }
        return object(clazz, depth);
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

    private static Map<String, Object> object(Class<?> clazz, int depth) {
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        if (clazz.isRecord()) {
            for (RecordComponent component : clazz.getRecordComponents()) {
                properties.put(component.getName(), of(component.getGenericType(), depth + 1));
                if (component.getType().isPrimitive()) {
                    required.add(component.getName());
                }
            }
        } else {
            for (Class<?> current = clazz; current != null && current != Object.class;
                 current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    int modifiers = field.getModifiers();
                    if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers) || field.isSynthetic()) {
                        continue;
                    }
                    properties.putIfAbsent(field.getName(), of(field.getGenericType(), depth + 1));
                }
            }
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        return schema;
    }
}
