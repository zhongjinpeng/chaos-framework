package com.chaos.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 对话请求。
 *
 * @param system          系统提示词，可以为 {@code null}
 * @param messages        对话历史，至少一条，第一条必须是用户消息
 * @param tools           可供模型调用的工具
 * @param maxTokens       最大输出 token 数，{@code null} 表示使用模型配置的默认值
 * @param providerOptions 厂商专有参数，原样合并进请求体（例如通义千问的 {@code enable_thinking}、
 *                        {@code temperature}）；不能覆盖框架管理的字段（model、messages、tools、stream 等）
 * @param responseFormat  要求模型按指定 JSON Schema 输出，{@code null} 表示不限制；通常由
 *                        {@code com.chaos.ai.structured.StructuredChat} 设置
 * @param promptRef       所用提示词模板的 {@code 名称@版本}，只用于成本统计与审计，不发送给厂商；没有时为 {@code null}
 * @author Michael
 * @since 4.1.0
 */
public record ChatRequest(String system, List<ChatMessage> messages, List<ToolSpec> tools, Integer maxTokens,
                          Map<String, Object> providerOptions, ResponseFormat responseFormat, String promptRef) {

    public ChatRequest {
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        if (messages.isEmpty()) {
            throw new IllegalArgumentException("messages must not be empty");
        }
        if (messages.getFirst().role() != ChatMessage.Role.USER) {
            throw new IllegalArgumentException("first message must be a user message");
        }
        tools = tools == null ? List.of() : List.copyOf(tools);
        long distinctTools = tools.stream().map(ToolSpec::name).distinct().count();
        if (distinctTools != tools.size()) {
            throw new IllegalArgumentException("tool names must be unique");
        }
        if (maxTokens != null && maxTokens <= 0) {
            throw new IllegalArgumentException("maxTokens must be positive");
        }
        providerOptions = providerOptions == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(providerOptions));
        promptRef = promptRef == null || promptRef.isBlank() ? null : promptRef;
    }

    /**
     * 创建不限制输出格式、未关联提示词模板的请求。
     */
    public ChatRequest(String system, List<ChatMessage> messages, List<ToolSpec> tools, Integer maxTokens,
                       Map<String, Object> providerOptions) {
        this(system, messages, tools, maxTokens, providerOptions, null, null);
    }

    /**
     * 请求中是否包含非文本媒体片段（例如图片）。
     */
    public boolean hasMedia() {
        return messages.stream().anyMatch(ChatMessage::hasMedia);
    }

    /**
     * 单轮用户提问。
     */
    public static ChatRequest of(String userMessage) {
        return builder().user(userMessage).build();
    }

    /**
     * 创建构建器。
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 基于当前请求创建构建器，常用于工具调用循环里追加消息。
     */
    public Builder toBuilder() {
        Builder builder = new Builder().system(system).maxTokens(maxTokens)
                .responseFormat(responseFormat).promptRef(promptRef);
        builder.messages.addAll(messages);
        builder.tools.addAll(tools);
        builder.providerOptions.putAll(providerOptions);
        return builder;
    }

    /**
     * {@link ChatRequest} 构建器。
     */
    public static final class Builder {

        private final List<ChatMessage> messages = new ArrayList<>();
        private final List<ToolSpec> tools = new ArrayList<>();
        private final Map<String, Object> providerOptions = new LinkedHashMap<>();
        private String system;
        private Integer maxTokens;
        private ResponseFormat responseFormat;
        private String promptRef;

        private Builder() {
        }

        /** 设置系统提示词。 */
        public Builder system(String system) {
            this.system = system;
            return this;
        }

        /** 追加一条用户消息。 */
        public Builder user(String content) {
            return message(ChatMessage.user(content));
        }

        /** 追加一条多模态用户消息。 */
        public Builder user(List<ContentPart> parts) {
            return message(ChatMessage.user(parts));
        }

        /** 追加一条带可选前缀文本的多模态用户消息。 */
        public Builder user(String text, List<ContentPart> parts) {
            return message(ChatMessage.user(text, parts));
        }

        /** 追加一条助手消息。 */
        public Builder assistant(String content) {
            return message(ChatMessage.assistant(content));
        }

        /** 追加一条消息。 */
        public Builder message(ChatMessage message) {
            messages.add(Objects.requireNonNull(message, "message"));
            return this;
        }

        /** 追加多条消息。 */
        public Builder messages(List<ChatMessage> messages) {
            messages.forEach(this::message);
            return this;
        }

        /** 追加一个工具。 */
        public Builder tool(ToolSpec tool) {
            tools.add(Objects.requireNonNull(tool, "tool"));
            return this;
        }

        /** 设置最大输出 token 数。 */
        public Builder maxTokens(Integer maxTokens) {
            this.maxTokens = maxTokens;
            return this;
        }

        /** 设置一个厂商专有参数。 */
        public Builder providerOption(String key, Object value) {
            providerOptions.put(Objects.requireNonNull(key, "key"), value);
            return this;
        }

        /** 设置输出格式。 */
        public Builder responseFormat(ResponseFormat responseFormat) {
            this.responseFormat = responseFormat;
            return this;
        }

        /** 设置所用提示词模板的 {@code 名称@版本}。 */
        public Builder promptRef(String promptRef) {
            this.promptRef = promptRef;
            return this;
        }

        /** 构建请求。 */
        public ChatRequest build() {
            return new ChatRequest(system, messages, tools, maxTokens, providerOptions, responseFormat, promptRef);
        }
    }
}
