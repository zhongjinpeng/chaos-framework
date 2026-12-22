package com.chaos.ai.structured;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.FinishReason;
import com.chaos.ai.ResponseFormat;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.tool.JsonSchemas;
import com.chaos.core.annotation.Beta;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * 让模型直接返回 Java 对象：由类型生成 JSON Schema 传给模型，校验并转换结果，不符合时把错误发回模型修正。
 *
 * <pre>
 * record Invoice(&#64;AiField(description = "发票号码") String number, BigDecimal amount, Optional&lt;LocalDate&gt; date) { }
 *
 * Invoice invoice = StructuredChat.of(chatModels.get("extract"))
 *         .call(ChatRequest.of("提取发票信息：" + text), Invoice.class).value();
 * </pre>
 *
 * <p>字段默认必填；可以缺失的字段用 {@code Optional} 或 {@code @AiField(required = false)} 声明，否则模型只能编造一个值。
 * 模型输出仍是不可信输入：格式正确不代表内容正确，业务规则用 {@link Builder#validator} 校验。</p>
 *
 * <p>实例线程安全。不支持带工具的请求。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@Beta
public final class StructuredChat {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    /** 根类型不是 object（列表、标量）时的包装字段。 */
    private static final String WRAPPER = "value";

    private static final int MAX_ERRORS = 10;

    private final ChatModel model;
    private final int maxRepairs;
    private final Function<Object, List<String>> validator;

    private StructuredChat(Builder builder) {
        this.model = builder.model;
        this.maxRepairs = builder.maxRepairs;
        this.validator = builder.validator;
    }

    /**
     * 使用默认设置：格式不符时最多修复 1 次，不做额外业务校验。
     */
    public static StructuredChat of(ChatModel model) {
        return builder(model).build();
    }

    /**
     * 创建构建器。
     */
    public static Builder builder(ChatModel model) {
        return new Builder(model);
    }

    /**
     * 调用模型并转换为指定类型。
     *
     * @throws AiException 调用失败；输出不符合结构为 {@link AiErrorCode#AI_OUTPUT_INVALID}，
     *                     模型拒答为 {@link AiErrorCode#AI_CONTENT_FORBIDDEN}
     */
    public <T> StructuredResponse<T> call(ChatRequest request, Class<T> type) {
        return call(request, (Type) type);
    }

    /**
     * 调用模型并转换为带泛型的类型，例如 {@code new TypeReference<List<Item>>() { }}。
     */
    public <T> StructuredResponse<T> call(ChatRequest request, TypeReference<T> type) {
        return call(request, type.getType());
    }

    private <T> StructuredResponse<T> call(ChatRequest request, Type type) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(type, "type");
        if (!request.tools().isEmpty()) {
            throw new IllegalArgumentException("structured output does not support requests with tools");
        }
        Map<String, Object> typeSchema = JsonSchemas.strictOf(type);
        boolean wrapped = !"object".equals(typeSchema.get("type"));
        Map<String, Object> schema = wrapped ? wrap(typeSchema) : typeSchema;
        JavaType javaType = MAPPER.getTypeFactory().constructType(type);
        ChatRequest current = request.toBuilder()
                .responseFormat(new ResponseFormat(formatName(javaType), MAPPER.writeValueAsString(schema),
                        JsonSchemas.isStrict(schema)))
                .build();
        TokenUsage usage = TokenUsage.EMPTY;
        for (int attempt = 1; ; attempt++) {
            ChatResponse response = model.chat(current);
            usage = usage.plus(response.usage());
            requireUsable(response);
            List<String> errors = new ArrayList<>();
            T value = convert(response.text(), schema, wrapped, javaType, errors);
            if (errors.isEmpty()) {
                return new StructuredResponse<>(value, response, usage, attempt);
            }
            if (attempt > maxRepairs) {
                // 只带校验错误，不带模型原文：原文可能含用户数据
                throw new AiException(AiErrorCode.AI_OUTPUT_INVALID, model.info().provider(),
                        "output invalid after " + attempt + " attempt(s): " + String.join("; ", errors));
            }
            ChatRequest.Builder repair = current.toBuilder();
            if (!response.text().isBlank()) {
                repair.message(ChatMessage.assistant(response.text()));
            }
            current = repair.user("The previous output is invalid:\n- " + String.join("\n- ", errors)
                    + "\nReturn the corrected JSON object only.").build();
        }
    }

    private void requireUsable(ChatResponse response) {
        if (response.finishReason() == FinishReason.CONTENT_FILTER) {
            throw new AiException(AiErrorCode.AI_CONTENT_FORBIDDEN, model.info().provider(), "model refused to answer");
        }
        if (response.finishReason() == FinishReason.LENGTH) {
            // 截断时重试只会再次截断
            throw new AiException(AiErrorCode.AI_OUTPUT_INVALID, model.info().provider(),
                    "output truncated by max tokens, increase maxTokens");
        }
    }

    private <T> T convert(String text, Map<String, Object> schema, boolean wrapped, JavaType type,
                          List<String> errors) {
        JsonNode root;
        try {
            root = MAPPER.readTree(stripCodeFence(text));
        } catch (JacksonException e) {
            errors.add("output is not valid JSON");
            return null;
        }
        validate(root, schema, "$", errors);
        if (!errors.isEmpty()) {
            return null;
        }
        T value;
        try {
            value = MAPPER.readerFor(type).readValue(wrapped ? root.get(WRAPPER) : root);
        } catch (JacksonException e) {
            errors.add("cannot convert to the required type: " + e.getOriginalMessage());
            return null;
        }
        if (value == null) {
            errors.add("$: must not be null");
            return null;
        }
        List<String> violations = validator.apply(value);
        if (violations != null) {
            violations.stream().limit(MAX_ERRORS).forEach(errors::add);
        }
        return value;
    }

    /**
     * 只校验 {@link JsonSchemas} 会生成的关键字：type、properties、required、items、enum、anyOf。
     */
    @SuppressWarnings("unchecked")
    private static void validate(JsonNode node, Map<String, Object> schema, String path, List<String> errors) {
        if (errors.size() >= MAX_ERRORS) {
            return;
        }
        if (schema.get("anyOf") instanceof List<?> options) {
            if (node != null && !node.isNull()) {
                validate(node, (Map<String, Object>) options.getFirst(), path, errors);
            }
            return;
        }
        String type = (String) schema.get("type");
        if (node == null || !matches(node, type)) {
            errors.add(path + ": must be " + type);
            return;
        }
        if (schema.get("enum") instanceof List<?> values && !values.contains(node.stringValue())) {
            errors.add(path + ": must be one of " + values);
        }
        if ("array".equals(type) && schema.get("items") instanceof Map<?, ?> items) {
            for (int i = 0; i < node.size(); i++) {
                validate(node.get(i), (Map<String, Object>) items, path + "[" + i + "]", errors);
            }
        }
        if (schema.get("properties") instanceof Map<?, ?> properties) {
            List<?> required = (List<?>) schema.getOrDefault("required", List.of());
            for (Map.Entry<?, ?> property : properties.entrySet()) {
                JsonNode child = node.get((String) property.getKey());
                if (child == null && !required.contains(property.getKey())) {
                    continue;
                }
                validate(child, (Map<String, Object>) property.getValue(), path + "." + property.getKey(), errors);
            }
        }
    }

    private static boolean matches(JsonNode node, String type) {
        return switch (type) {
            case "object" -> node.isObject();
            case "array" -> node.isArray();
            case "string" -> node.isString();
            case "boolean" -> node.isBoolean();
            case "integer" -> node.isIntegralNumber();
            case "number" -> node.isNumber();
            default -> true;
        };
    }

    private static Map<String, Object> wrap(Map<String, Object> schema) {
        return Map.of("type", "object", "properties", Map.of(WRAPPER, schema), "required", List.of(WRAPPER),
                "additionalProperties", false);
    }

    private static String formatName(JavaType type) {
        String name = type.getRawClass().getSimpleName().replaceAll("[^a-zA-Z0-9_-]", "_");
        return name.isEmpty() ? "output" : name.substring(0, Math.min(name.length(), 64));
    }

    /**
     * 部分模型即使被要求不加代码块也会加。
     */
    static String stripCodeFence(String text) {
        String value = text.strip();
        if (!value.startsWith("```") || !value.endsWith("```") || value.length() < 6) {
            return value;
        }
        int firstLine = value.indexOf('\n');
        return firstLine < 0 ? value : value.substring(firstLine + 1, value.length() - 3).strip();
    }

    /**
     * {@link StructuredChat} 构建器。
     */
    public static final class Builder {

        private final ChatModel model;
        private int maxRepairs = 1;
        private Function<Object, List<String>> validator = value -> List.of();

        private Builder(ChatModel model) {
            this.model = Objects.requireNonNull(model, "model");
        }

        /**
         * 输出不符合要求时最多让模型修正几次，每次都会产生一次完整的模型调用。
         */
        public Builder maxRepairs(int maxRepairs) {
            if (maxRepairs < 0) {
                throw new IllegalArgumentException("maxRepairs must not be negative");
            }
            this.maxRepairs = maxRepairs;
            return this;
        }

        /**
         * 业务校验，返回错误列表，非空时发回模型修正。例如接入 Jakarta Validation：
         * {@code value -> validator.validate(value).stream().map(v -> v.getPropertyPath() + ": " + v.getMessage()).toList()}。
         */
        public Builder validator(Function<Object, List<String>> validator) {
            this.validator = Objects.requireNonNull(validator, "validator");
            return this;
        }

        /** 构建。 */
        public StructuredChat build() {
            return new StructuredChat(this);
        }
    }
}
