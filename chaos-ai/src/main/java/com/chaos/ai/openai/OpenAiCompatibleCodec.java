package com.chaos.ai.openai;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ContentPart;
import com.chaos.ai.FinishReason;
import com.chaos.ai.ResponseFormat;
import com.chaos.ai.StructuredOutputMode;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.ToolCall;
import com.chaos.ai.ToolSpec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * OpenAI {@code /chat/completions} 协议的请求编码与响应、错误解析。
 *
 * <p>兼容各家差异：推理内容字段 {@code reasoning_content}（DeepSeek、通义千问）与 {@code reasoning}（部分 vLLM 版本）、
 * 缓存命中字段 {@code prompt_tokens_details.cached_tokens}（OpenAI、通义千问）与 {@code prompt_cache_hit_tokens}（DeepSeek）、
 * 智谱的 {@code sensitive} 停止原因。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
final class OpenAiCompatibleCodec {

    /** 框架管理的请求字段，providerOptions 不能覆盖。 */
    static final Set<String> RESERVED_KEYS = Set.of("model", "messages", "tools", "stream", "stream_options");

    private static final String RESPONSE_FORMAT = "response_format";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final OpenAiCompatibleOptions options;

    OpenAiCompatibleCodec(OpenAiCompatibleOptions options) {
        this.options = options;
    }

    /**
     * 编码请求体。
     */
    byte[] encode(ChatRequest request, boolean stream) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", options.modelId());
        ArrayNode messages = body.putArray("messages");
        StructuredOutputMode outputMode = options.capabilities().structuredOutput();
        ResponseFormat format = request.responseFormat();
        String system = format == null || outputMode == StructuredOutputMode.JSON_SCHEMA
                ? request.system() : format.appendTo(request.system());
        if (system != null && !system.isBlank()) {
            messages.addObject().put("role", "system").put("content", system);
        }
        for (ChatMessage message : request.messages()) {
            messages.add(encodeMessage(message));
        }
        if (!request.tools().isEmpty()) {
            ArrayNode tools = body.putArray("tools");
            for (ToolSpec tool : request.tools()) {
                ObjectNode function = tools.addObject().put("type", "function").putObject("function");
                function.put("name", tool.name());
                function.put("description", tool.description());
                function.set("parameters", parseSchema(tool));
            }
        }
        Integer maxTokens = request.maxTokens() != null ? request.maxTokens() : options.defaultMaxTokens();
        if (maxTokens != null) {
            body.put("max_tokens", maxTokens);
        }
        if (format != null) {
            encodeResponseFormat(body, format, outputMode);
        }
        for (Map.Entry<String, Object> option : request.providerOptions().entrySet()) {
            if (RESERVED_KEYS.contains(option.getKey())) {
                throw new IllegalArgumentException("providerOptions must not override '" + option.getKey() + "'");
            }
            if (format != null && RESPONSE_FORMAT.equals(option.getKey())) {
                throw new IllegalArgumentException("providerOptions must not override 'response_format' "
                        + "when the request already has a response format");
            }
            body.set(option.getKey(), MAPPER.valueToTree(option.getValue()));
        }
        if (stream) {
            body.put("stream", true);
            if (options.streamUsage()) {
                body.putObject("stream_options").put("include_usage", true);
            }
        }
        return MAPPER.writeValueAsBytes(body);
    }

    private static void encodeResponseFormat(ObjectNode body, ResponseFormat format, StructuredOutputMode mode) {
        switch (mode) {
            case JSON_SCHEMA -> {
                ObjectNode schema = body.putObject(RESPONSE_FORMAT).put("type", "json_schema").putObject("json_schema");
                schema.put("name", format.name());
                schema.put("strict", format.strict());
                schema.set("schema", MAPPER.readTree(format.jsonSchema()));
            }
            case JSON_OBJECT -> body.putObject(RESPONSE_FORMAT).put("type", "json_object");
            case PROMPT -> {
                // 只靠系统提示词约束
            }
        }
    }

    /**
     * 解析非流式响应。
     */
    ChatResponse decode(byte[] bytes) {
        JsonNode root = readTree(bytes);
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            throw errorFromBody(200, root, new String(bytes, StandardCharsets.UTF_8));
        }
        JsonNode choice = choices.get(0);
        JsonNode message = choice.path("message");
        List<ToolCall> toolCalls = new ArrayList<>();
        JsonNode calls = message.path("tool_calls");
        if (calls.isArray()) {
            int index = 0;
            for (JsonNode call : calls) {
                JsonNode function = call.path("function");
                String id = text(call.path("id"));
                toolCalls.add(new ToolCall(id == null || id.isEmpty() ? "call_" + index : id,
                        requireText(function.path("name"), "tool call name"), text(function.path("arguments"))));
                index++;
            }
        }
        String reasoning = text(message.path("reasoning_content"));
        if (reasoning == null) {
            reasoning = text(message.path("reasoning"));
        }
        return new ChatResponse(text(message.path("content")), reasoning, toolCalls,
                finishReason(text(choice.path("finish_reason")), !toolCalls.isEmpty()),
                usage(root.path("usage")), modelId(root));
    }

    /**
     * 把错误响应转成异常。
     */
    AiException error(int status, byte[] bytes) {
        String raw = new String(bytes, StandardCharsets.UTF_8);
        JsonNode root;
        try {
            root = MAPPER.readTree(raw);
        } catch (JacksonException e) {
            root = MAPPER.missingNode();
        }
        return errorFromBody(status, root == null ? MAPPER.missingNode() : root, raw);
    }

    String modelId(JsonNode root) {
        String model = text(root.path("model"));
        return model == null || model.isEmpty() ? options.modelId() : model;
    }

    JsonNode readTree(byte[] bytes) {
        try {
            JsonNode node = MAPPER.readTree(bytes);
            if (node == null || !node.isObject()) {
                throw new AiException(AiErrorCode.AI_PROVIDER_ERROR, options.provider(), 200,
                        "response is not a JSON object", null);
            }
            return node;
        } catch (JacksonException e) {
            throw new AiException(AiErrorCode.AI_PROVIDER_ERROR, options.provider(), 200,
                    "response is not valid JSON: " + e.getOriginalMessage(), e);
        }
    }

    TokenUsage usage(JsonNode usage) {
        if (!usage.isObject()) {
            return TokenUsage.EMPTY;
        }
        long cached = usage.path("prompt_tokens_details").path("cached_tokens").asLong(0);
        if (cached == 0) {
            cached = usage.path("prompt_cache_hit_tokens").asLong(0);
        }
        return new TokenUsage(Math.max(0, usage.path("prompt_tokens").asLong(0)),
                Math.max(0, usage.path("completion_tokens").asLong(0)), Math.max(0, cached));
    }

    static FinishReason finishReason(String value, boolean hasToolCalls) {
        if (hasToolCalls) {
            return FinishReason.TOOL_CALLS;
        }
        if (value == null) {
            return FinishReason.OTHER;
        }
        return switch (value) {
            case "stop", "eos", "end_turn" -> FinishReason.STOP;
            case "length", "max_tokens" -> FinishReason.LENGTH;
            case "tool_calls", "function_call" -> FinishReason.TOOL_CALLS;
            case "content_filter", "sensitive" -> FinishReason.CONTENT_FILTER;
            default -> FinishReason.OTHER;
        };
    }

    /**
     * 字符串或数字节点的文本；缺失、null 或其它类型返回 {@code null}。
     */
    static String text(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isString()) {
            return node.stringValue();
        }
        return node.isNumber() || node.isBoolean() ? node.asString() : null;
    }

    static JsonMapper mapper() {
        return MAPPER;
    }

    private String requireText(JsonNode node, String name) {
        String value = text(node);
        if (value == null || value.isEmpty()) {
            throw new AiException(AiErrorCode.AI_PROVIDER_ERROR, options.provider(), 200, name + " is missing", null);
        }
        return value;
    }

    private ObjectNode encodeMessage(ChatMessage message) {
        ObjectNode node = MAPPER.createObjectNode();
        switch (message.role()) {
            case USER -> encodeUserMessage(node, message);
            case ASSISTANT -> {
                node.put("role", "assistant");
                if (message.content() == null) {
                    node.putNull("content");
                } else {
                    node.put("content", message.content());
                }
                if (!message.toolCalls().isEmpty()) {
                    ArrayNode calls = node.putArray("tool_calls");
                    for (ToolCall call : message.toolCalls()) {
                        ObjectNode function = calls.addObject().put("id", call.id()).put("type", "function")
                                .putObject("function");
                        function.put("name", call.name());
                        function.put("arguments", call.argumentsJson());
                    }
                }
            }
            case TOOL -> node.put("role", "tool").put("tool_call_id", message.toolCallId())
                    .put("content", message.content());
            default -> throw new IllegalArgumentException("unsupported role " + message.role());
        }
        return node;
    }

    private static void encodeUserMessage(ObjectNode node, ChatMessage message) {
        node.put("role", "user");
        if (!message.hasMedia()) {
            node.put("content", message.content());
            return;
        }
        ArrayNode content = node.putArray("content");
        for (ContentPart part : message.parts()) {
            switch (part) {
                case ContentPart.TextPart text -> content.addObject()
                        .put("type", "text")
                        .put("text", text.text());
                case ContentPart.ImageDataPart image -> content.addObject()
                        .put("type", "image_url")
                        .putObject("image_url")
                        .put("url", image.toDataUri());
                case ContentPart.ImageUrlPart image -> {
                    ObjectNode imageUrl = content.addObject()
                            .put("type", "image_url")
                            .putObject("image_url")
                            .put("url", image.url());
                    if (image.detail() != null) {
                        imageUrl.put("detail", image.detail());
                    }
                }
            }
        }
    }

    private static JsonNode parseSchema(ToolSpec tool) {
        try {
            JsonNode schema = MAPPER.readTree(tool.parametersJsonSchema());
            if (schema == null || !schema.isObject()) {
                throw new IllegalArgumentException("tool '" + tool.name() + "' parameters schema must be a JSON object");
            }
            return schema;
        } catch (JacksonException e) {
            throw new IllegalArgumentException("tool '" + tool.name() + "' parameters schema is not valid JSON", e);
        }
    }

    private AiException errorFromBody(int status, JsonNode root, String raw) {
        JsonNode error = root.path("error");
        String code = text(error.path("code"));
        if (code == null) {
            code = text(root.path("code"));
        }
        String type = text(error.path("type"));
        String message = text(error.path("message"));
        if (message == null) {
            message = text(root.path("message"));
        }
        String detail = (code == null ? "" : "code=" + code + " ") + (type == null ? "" : "type=" + type + " ")
                + (message == null ? raw : message);
        AiErrorCode errorCode;
        if (isContentFilter(code) || isContentFilter(type)) {
            errorCode = AiErrorCode.AI_CONTENT_FORBIDDEN;
        } else if ("insufficient_quota".equals(code) || "insufficient_quota".equals(type)) {
            errorCode = AiErrorCode.AI_PROVIDER_ERROR;
        } else if (status == 429) {
            errorCode = AiErrorCode.AI_RATE_LIMITED;
        } else if (status == 408 || status == 504) {
            errorCode = AiErrorCode.AI_TIMEOUT;
        } else if (status >= 500) {
            errorCode = AiErrorCode.AI_UNAVAILABLE;
        } else {
            errorCode = AiErrorCode.AI_PROVIDER_ERROR;
        }
        return new AiException(errorCode, options.provider(), status, detail.strip(), null);
    }

    private boolean isContentFilter(String value) {
        return value != null && options.contentFilterCodes().contains(value);
    }
}
