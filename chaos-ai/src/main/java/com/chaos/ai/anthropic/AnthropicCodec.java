package com.chaos.ai.anthropic;

import com.anthropic.core.JsonValue;
import com.anthropic.core.ObjectMappers;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.SseException;
import com.anthropic.models.messages.Base64ImageSource;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.JsonOutputFormat;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlockParam;
import com.anthropic.models.messages.UrlImageSource;
import com.anthropic.models.messages.Usage;
import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ContentPart;
import com.chaos.ai.FinishReason;
import com.chaos.ai.ProviderPayload;
import com.chaos.ai.ResponseFormat;
import com.chaos.ai.StructuredOutputMode;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.ToolCall;
import com.chaos.ai.ToolSpec;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * 统一模型与 Anthropic SDK 模型之间的转换，以及 SDK 异常到 {@link AiException} 的映射。
 *
 * @author Michael
 * @since 4.1.0
 */
final class AnthropicCodec {

    /** {@link ProviderPayload} 格式：SDK 序列化的助手 {@code MessageParam}，含 thinking 块与签名。 */
    static final String PAYLOAD_FORMAT = "anthropic.message.v1";

    static final Set<String> RESERVED_KEYS = Set.of("model", "messages", "system", "tools", "max_tokens", "stream");

    private static final JsonMapper MAPPER = ObjectMappers.jsonMapper();

    private final AnthropicOptions options;

    AnthropicCodec(AnthropicOptions options) {
        this.options = options;
    }

    MessageCreateParams encode(ChatRequest request) {
        MessageCreateParams.Builder builder = MessageCreateParams.builder()
                .model(options.modelId())
                .maxTokens(request.maxTokens() != null ? request.maxTokens() : options.defaultMaxTokens());
        ResponseFormat format = request.responseFormat();
        boolean nativeSchema = format != null && format.strict()
                && options.capabilities().structuredOutput() == StructuredOutputMode.JSON_SCHEMA;
        String system = format == null || nativeSchema ? request.system() : format.appendTo(request.system());
        if (system != null && !system.isBlank()) {
            builder.system(system);
        }
        if (nativeSchema) {
            builder.outputConfig(OutputConfig.builder()
                    .format(JsonOutputFormat.builder()
                            .schema(read(format.jsonSchema(), JsonOutputFormat.Schema.class, "response schema"))
                            .build())
                    .build());
        }
        for (ToolSpec tool : request.tools()) {
            Tool.Builder spec = Tool.builder()
                    .name(tool.name())
                    .inputSchema(read(tool.parametersJsonSchema(), Tool.InputSchema.class, "tool schema"));
            if (tool.description() != null && !tool.description().isBlank()) {
                spec.description(tool.description());
            }
            builder.addTool(spec.build());
        }
        builder.messages(messages(request.messages()));
        for (Map.Entry<String, Object> option : request.providerOptions().entrySet()) {
            if (RESERVED_KEYS.contains(option.getKey())) {
                throw new IllegalArgumentException("providerOptions must not override '" + option.getKey() + "'");
            }
            if (nativeSchema && "output_config".equals(option.getKey())) {
                throw new IllegalArgumentException("providerOptions must not override 'output_config' "
                        + "when the request already has a response format");
            }
            builder.putAdditionalBodyProperty(option.getKey(), JsonValue.from(option.getValue()));
        }
        return builder.build();
    }

    /**
     * 连续的 user 角色内容（工具结果、用户文本）合并到同一条 user 消息里：Messages API 要求工具结果紧跟在
     * 发起调用的助手消息之后，且同一轮的全部工具结果放在一条消息中；对话中断后用户直接追问时，
     * 未完成的工具结果与新问题也会合并在一起。
     */
    private List<MessageParam> messages(List<ChatMessage> messages) {
        List<MessageParam> result = new ArrayList<>(messages.size());
        List<ContentBlockParam> pendingUser = new ArrayList<>();
        for (ChatMessage message : messages) {
            switch (message.role()) {
                case TOOL -> pendingUser.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                        .toolUseId(message.toolCallId())
                        .content(message.content())
                        .build()));
                case USER -> appendUserBlocks(message, pendingUser);
                default -> {
                    flushUser(pendingUser, result);
                    result.add(assistant(message));
                }
            }
        }
        flushUser(pendingUser, result);
        return result;
    }

    private static void appendUserBlocks(ChatMessage message, List<ContentBlockParam> pendingUser) {
        if (!message.hasMedia()) {
            pendingUser.add(ContentBlockParam.ofText(message.content()));
            return;
        }
        for (ContentPart part : message.parts()) {
            switch (part) {
                case ContentPart.TextPart text -> pendingUser.add(ContentBlockParam.ofText(text.text()));
                case ContentPart.ImageDataPart image -> pendingUser.add(ContentBlockParam.ofImage(
                        Base64ImageSource.builder()
                                .mediaType(imageMediaType(image.mediaType()))
                                .data(image.base64Data())
                                .build()));
                case ContentPart.ImageUrlPart image -> pendingUser.add(ContentBlockParam.ofImage(
                        UrlImageSource.builder()
                                .url(image.url())
                                .build()));
            }
        }
    }

    private static Base64ImageSource.MediaType imageMediaType(String mediaType) {
        return switch (mediaType) {
            case "image/jpeg" -> Base64ImageSource.MediaType.IMAGE_JPEG;
            case "image/png" -> Base64ImageSource.MediaType.IMAGE_PNG;
            case "image/gif" -> Base64ImageSource.MediaType.IMAGE_GIF;
            case "image/webp" -> Base64ImageSource.MediaType.IMAGE_WEBP;
            default -> Base64ImageSource.MediaType.of(mediaType);
        };
    }

    private static void flushUser(List<ContentBlockParam> pendingUser, List<MessageParam> result) {
        if (pendingUser.isEmpty()) {
            return;
        }
        result.add(MessageParam.ofUserOfContentBlockParams(List.copyOf(pendingUser)));
        pendingUser.clear();
    }

    private MessageParam assistant(ChatMessage message) {
        ProviderPayload payload = message.providerPayload();
        if (payload != null && payload.is(PAYLOAD_FORMAT)) {
            // 原样回放：thinking 块必须与产生时逐字节一致
            return read(payload.data(), MessageParam.class, "provider payload");
        }
        if (message.toolCalls().isEmpty()) {
            return MessageParam.ofAssistant(message.content());
        }
        List<ContentBlockParam> blocks = new ArrayList<>();
        if (message.content() != null && !message.content().isBlank()) {
            blocks.add(ContentBlockParam.ofText(message.content()));
        }
        for (ToolCall call : message.toolCalls()) {
            blocks.add(ContentBlockParam.ofToolUse(ToolUseBlockParam.builder()
                    .id(call.id())
                    .name(call.name())
                    .input(read(call.argumentsJson(), ToolUseBlockParam.Input.class, "tool arguments"))
                    .build()));
        }
        return MessageParam.ofAssistantOfContentBlockParams(blocks);
    }

    ChatResponse decode(Message message) {
        StringBuilder text = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        List<ToolCall> toolCalls = new ArrayList<>();
        for (ContentBlock block : message.content()) {
            block.text().ifPresent(value -> text.append(value.text()));
            block.thinking().ifPresent(value -> reasoning.append(value.thinking()));
            block.toolUse().ifPresent(value -> toolCalls.add(
                    new ToolCall(value.id(), value.name(), write(value._input()))));
        }
        return new ChatResponse(text.toString(), reasoning.toString(), toolCalls,
                finishReason(message.stopReason().orElse(null), !toolCalls.isEmpty()),
                usage(message.usage()), message.model().asString(),
                new ProviderPayload(PAYLOAD_FORMAT, write(message.toParam())));
    }

    static FinishReason finishReason(StopReason reason, boolean hasToolCalls) {
        if (reason == null) {
            return hasToolCalls ? FinishReason.TOOL_CALLS : FinishReason.OTHER;
        }
        if (StopReason.END_TURN.equals(reason) || StopReason.STOP_SEQUENCE.equals(reason)) {
            return FinishReason.STOP;
        }
        if (StopReason.TOOL_USE.equals(reason)) {
            return FinishReason.TOOL_CALLS;
        }
        if (StopReason.MAX_TOKENS.equals(reason) || StopReason.MODEL_CONTEXT_WINDOW_EXCEEDED.equals(reason)) {
            return FinishReason.LENGTH;
        }
        if (StopReason.REFUSAL.equals(reason)) {
            return FinishReason.CONTENT_FILTER;
        }
        return FinishReason.OTHER;
    }

    /**
     * Messages API 的 {@code input_tokens} 不含缓存读写部分，这里加回去，与其它厂商“输入总量”的口径一致。
     */
    static TokenUsage usage(Usage usage) {
        long cacheRead = usage.cacheReadInputTokens().orElse(0L);
        long cacheWrite = usage.cacheCreationInputTokens().orElse(0L);
        return new TokenUsage(usage.inputTokens() + cacheRead + cacheWrite, usage.outputTokens(), cacheRead);
    }

    AiException error(Throwable throwable) {
        Throwable cause = throwable;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof AiException aiException) {
            return aiException;
        }
        String provider = options.provider();
        if (cause instanceof SseException sse) {
            // 流中途的 error 事件：HTTP 状态已经是 200，按错误类型判断
            String body = describe(sse.body());
            AiErrorCode code = body.contains("overloaded_error") || body.contains("api_error")
                    ? AiErrorCode.AI_UNAVAILABLE
                    : body.contains("rate_limit_error") ? AiErrorCode.AI_RATE_LIMITED : AiErrorCode.AI_PROVIDER_ERROR;
            return new AiException(code, provider, sse.statusCode(), body, sse);
        }
        if (cause instanceof AnthropicServiceException service) {
            int status = service.statusCode();
            return new AiException(statusCode(status), provider, status, describe(service.body()), service);
        }
        if (cause instanceof AnthropicIoException io) {
            boolean timeout = io.getCause() instanceof InterruptedIOException;
            return new AiException(timeout ? AiErrorCode.AI_TIMEOUT : AiErrorCode.AI_UNAVAILABLE, provider, 0,
                    String.valueOf(io.getMessage()), io);
        }
        return new AiException(AiErrorCode.AI_PROVIDER_ERROR, provider, 0,
                cause.getClass().getSimpleName() + ": " + cause.getMessage(), cause);
    }

    static AiErrorCode statusCode(int status) {
        if (status == 429) {
            return AiErrorCode.AI_RATE_LIMITED;
        }
        if (status == 408 || status == 504) {
            return AiErrorCode.AI_TIMEOUT;
        }
        // 529 overloaded 也落在这里
        if (status >= 500) {
            return AiErrorCode.AI_UNAVAILABLE;
        }
        return AiErrorCode.AI_PROVIDER_ERROR;
    }

    private static String describe(JsonValue body) {
        try {
            return MAPPER.writeValueAsString(body);
        } catch (JsonProcessingException | RuntimeException e) {
            return String.valueOf(body);
        }
    }

    static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize " + value.getClass().getSimpleName(), e);
        }
    }

    private static <T> T read(String json, Class<T> type, String what) {
        try {
            return MAPPER.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("invalid " + what + ": " + e.getOriginalMessage(), e);
        }
    }
}
