package com.chaos.ai.tool;

import com.chaos.ai.ToolSpec;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 由 {@link AiTool} 方法生成的工具：按参数类型生成 JSON Schema，调用时用 Jackson 把模型给出的参数转换为方法参数。
 *
 * <ul>
 *     <li>返回 {@code String} 时原样返回给模型，返回 {@code void} 或 {@code null} 时返回 {@code {"result":"ok"}}，
 *     其它类型序列化为 JSON。</li>
 *     <li>缺少必填参数或类型不匹配时抛出 {@link ToolArgumentException}，错误信息返回给模型修正。</li>
 *     <li>方法本身抛出的异常原样抛出（去掉反射包装）。</li>
 * </ul>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class MethodToolCallback implements ToolCallback {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final String OK = "{\"result\":\"ok\"}";

    private final Object target;
    private final Method method;
    private final ToolSpec spec;
    private final boolean confirm;
    private final Method checkMethod;
    private final List<Argument> arguments;

    /**
     * @param target 调用目标（Spring 环境下应传入代理对象，使事务、权限等切面生效）
     * @param method 带 {@link AiTool} 注解的方法；可以是目标类上的方法，调用时按名称与参数类型在 {@code target} 上解析
     */
    public MethodToolCallback(Object target, Method method) {
        this.target = Objects.requireNonNull(target, "target");
        AiTool annotation = method.getAnnotation(AiTool.class);
        if (annotation == null) {
            throw new IllegalArgumentException(method + " is not annotated with @AiTool");
        }
        this.method = resolveOnTarget(target, method);
        this.confirm = annotation.confirm();
        this.checkMethod = annotation.check().isBlank() ? null : checkMethod(target, method, annotation);
        this.arguments = arguments(method);
        String name = annotation.name().isBlank() ? method.getName() : annotation.name();
        this.spec = new ToolSpec(name, annotation.description(), MAPPER.writeValueAsString(schema(arguments)));
    }

    private static Method checkMethod(Object target, Method method, AiTool annotation) {
        if (!annotation.confirm()) {
            throw new IllegalArgumentException(method + ": @AiTool(check) requires confirm = true");
        }
        try {
            return resolveOnTarget(target,
                    method.getDeclaringClass().getDeclaredMethod(annotation.check(), method.getParameterTypes()));
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(method.getDeclaringClass() + " has no method '" + annotation.check()
                    + "' with the same parameters as " + method.getName(), e);
        }
    }

    /**
     * 优先使用目标（代理）对象上的同签名 public 方法，使切面生效；JDK 接口代理时方法来自接口。
     */
    private static Method resolveOnTarget(Object target, Method method) {
        try {
            Method resolved = target.getClass().getMethod(method.getName(), method.getParameterTypes());
            // 非 public 类（内部类、匿名类）上的 public 方法也需要放开访问检查
            resolved.trySetAccessible();
            return resolved;
        } catch (NoSuchMethodException e) {
            if (!method.getDeclaringClass().isInstance(target)) {
                throw new IllegalArgumentException(target.getClass() + " does not expose " + method
                        + "; make the @AiTool method public", e);
            }
            method.setAccessible(true);
            return method;
        }
    }

    private static List<Argument> arguments(Method method) {
        List<Argument> result = new ArrayList<>();
        for (Parameter parameter : method.getParameters()) {
            AiToolParam annotation = parameter.getAnnotation(AiToolParam.class);
            String name = annotation != null && !annotation.name().isBlank() ? annotation.name() : parameter.getName();
            if ((annotation == null || annotation.name().isBlank()) && !parameter.isNamePresent()) {
                throw new IllegalStateException("cannot resolve parameter names of " + method
                        + ": compile with -parameters or set @AiToolParam(name = ...)");
            }
            boolean required = annotation == null || annotation.required() || parameter.getType().isPrimitive();
            String description = annotation == null ? "" : annotation.description();
            JavaType type = MAPPER.getTypeFactory().constructType(parameter.getParameterizedType());
            result.add(new Argument(name, description, required, type, parameter));
        }
        return result;
    }

    private static Map<String, Object> schema(List<Argument> arguments) {
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (Argument argument : arguments) {
            Map<String, Object> property = new LinkedHashMap<>(JsonSchemas.of(argument.parameter.getParameterizedType()));
            if (!argument.description.isBlank()) {
                property.put("description", argument.description);
            }
            properties.put(argument.name, property);
            if (argument.required) {
                required.add(argument.name);
            }
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public boolean requiresConfirmation() {
        return confirm;
    }

    @Override
    public void check(String argumentsJson) {
        Object[] values = parse(argumentsJson);
        if (checkMethod != null) {
            invoke(checkMethod, values);
        }
    }

    @Override
    public String call(String argumentsJson) {
        Object result = invoke(method, parse(argumentsJson));
        if (result == null) {
            return OK;
        }
        return result instanceof CharSequence text ? text.toString() : MAPPER.writeValueAsString(result);
    }

    private Object invoke(Method method, Object[] values) {
        try {
            return method.invoke(target, values);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("AI tool '" + spec.name() + "' failed", cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("AI tool '" + spec.name() + "' is not accessible", e);
        }
    }

    private Object[] parse(String argumentsJson) {
        JsonNode root;
        try {
            root = MAPPER.readTree(argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson);
        } catch (JacksonException e) {
            throw new ToolArgumentException("arguments must be a JSON object");
        }
        if (!root.isObject()) {
            throw new ToolArgumentException("arguments must be a JSON object");
        }
        Object[] values = new Object[arguments.size()];
        for (int i = 0; i < arguments.size(); i++) {
            Argument argument = arguments.get(i);
            JsonNode node = root.get(argument.name);
            if (node == null || node.isNull()) {
                if (argument.required) {
                    throw new ToolArgumentException("missing required argument '" + argument.name + "'");
                }
                continue;
            }
            try {
                values[i] = MAPPER.readerFor(argument.type).readValue(node);
            } catch (JacksonException e) {
                throw new ToolArgumentException("argument '" + argument.name + "' has invalid value, expected "
                        + argument.type.getRawClass().getSimpleName());
            }
        }
        return values;
    }

    private record Argument(String name, String description, boolean required, JavaType type, Parameter parameter) {
    }
}
