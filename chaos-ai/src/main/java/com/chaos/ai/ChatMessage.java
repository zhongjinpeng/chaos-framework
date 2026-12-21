package com.chaos.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 一条对话消息。系统提示词不放在消息里，见 {@link ChatRequest#system()}。
 *
 * @param role            角色
 * @param content         文本内容；助手消息只包含工具调用、或用户消息仅包含媒体片段时可以为 {@code null}；
 *                        用户消息携带 {@code parts} 时，该字段与其中文本片段拼接结果一致
 * @param toolCalls       助手消息发起的工具调用，其它角色为空列表
 * @param toolCallId      工具结果消息对应的调用 ID，其它角色为 {@code null}
 * @param providerPayload 厂商原始内容，仅助手消息可能携带，见 {@link ProviderPayload}
 * @param parts           多模态内容片段，仅用户消息可能携带；为空表示纯文本消息
 * @author Michael
 * @since 4.1.0
 */
public record ChatMessage(Role role, String content, List<ToolCall> toolCalls, String toolCallId,
                          ProviderPayload providerPayload, List<ContentPart> parts) {

    /** 剥离媒体片段后写入对话历史的占位文本。 */
    public static final String IMAGE_PLACEHOLDER = "[图片]";

    public ChatMessage {
        Objects.requireNonNull(role, "role");
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        parts = parts == null ? List.of() : List.copyOf(parts);
        if (!parts.isEmpty() && role != Role.USER) {
            throw new IllegalArgumentException(role + " message must not carry content parts");
        }
        switch (role) {
            case USER -> {
                if (parts.isEmpty()) {
                    requireText(content, "user message content");
                } else {
                    String derived = joinText(parts);
                    String normalized = content != null && content.isBlank() ? null : content;
                    if (normalized != null && !normalized.equals(derived)) {
                        throw new IllegalArgumentException(
                                "when parts is non-empty, put text inside ContentPart.TextPart instead of content");
                    }
                    content = derived;
                }
                requireNoToolFields(toolCalls, toolCallId, role);
            }
            case ASSISTANT -> {
                if ((content == null || content.isEmpty()) && toolCalls.isEmpty()) {
                    throw new IllegalArgumentException("assistant message needs content or tool calls");
                }
                if (toolCallId != null) {
                    throw new IllegalArgumentException("assistant message must not carry toolCallId");
                }
            }
            case TOOL -> {
                requireText(toolCallId, "toolCallId");
                Objects.requireNonNull(content, "tool result content");
                if (!toolCalls.isEmpty()) {
                    throw new IllegalArgumentException("tool result message must not carry tool calls");
                }
            }
            default -> throw new IllegalArgumentException("unsupported role " + role);
        }
        if (providerPayload != null && role != Role.ASSISTANT) {
            throw new IllegalArgumentException(role + " message must not carry provider payload");
        }
    }

    public ChatMessage(Role role, String content, List<ToolCall> toolCalls, String toolCallId) {
        this(role, content, toolCalls, toolCallId, null, List.of());
    }

    public ChatMessage(Role role, String content, List<ToolCall> toolCalls, String toolCallId,
                       ProviderPayload providerPayload) {
        this(role, content, toolCalls, toolCallId, providerPayload, List.of());
    }

    /**
     * 用户消息。
     */
    public static ChatMessage user(String content) {
        return new ChatMessage(Role.USER, content, List.of(), null);
    }

    /**
     * 多模态用户消息；若片段中仅包含文本，则归约为纯文本消息。
     */
    public static ChatMessage user(List<ContentPart> parts) {
        List<ContentPart> copy = List.copyOf(Objects.requireNonNull(parts, "parts"));
        if (copy.isEmpty()) {
            throw new IllegalArgumentException("user message parts must not be empty");
        }
        boolean hasMedia = copy.stream().anyMatch(ContentPart::isMedia);
        if (!hasMedia) {
            return user(joinText(copy));
        }
        return new ChatMessage(Role.USER, joinText(copy), List.of(), null, null, copy);
    }

    /**
     * 带可选前缀文本的多模态用户消息；{@code text} 为空白时忽略，{@code parts} 为空时退化为纯文本消息。
     */
    public static ChatMessage user(String text, List<ContentPart> parts) {
        List<ContentPart> extra = parts == null ? List.of() : List.copyOf(parts);
        boolean hasText = text != null && !text.isBlank();
        if (extra.isEmpty()) {
            return user(text);
        }
        if (!hasText) {
            return user(extra);
        }
        List<ContentPart> combined = new ArrayList<>(extra.size() + 1);
        combined.add(ContentPart.text(text));
        combined.addAll(extra);
        return user(combined);
    }

    /**
     * 助手的文本回复。
     */
    public static ChatMessage assistant(String content) {
        return new ChatMessage(Role.ASSISTANT, content, List.of(), null);
    }

    /**
     * 助手消息，带工具调用；把模型的 {@link ChatResponse} 原样追加回对话时使用。
     */
    public static ChatMessage assistant(String content, List<ToolCall> toolCalls) {
        return new ChatMessage(Role.ASSISTANT, content, toolCalls, null);
    }

    /**
     * 助手消息，带工具调用和厂商原始内容；{@link ChatResponse#toMessage()} 使用。
     */
    public static ChatMessage assistant(String content, List<ToolCall> toolCalls, ProviderPayload providerPayload) {
        return new ChatMessage(Role.ASSISTANT, content, toolCalls, null, providerPayload);
    }

    /**
     * 工具执行结果。
     *
     * @param toolCallId 对应 {@link ToolCall#id()}
     * @param content    结果文本，通常是 JSON
     */
    public static ChatMessage toolResult(String toolCallId, String content) {
        return new ChatMessage(Role.TOOL, content, List.of(), toolCallId);
    }

    /**
     * 是否包含非文本媒体片段（例如图片）。
     */
    public boolean hasMedia() {
        return parts.stream().anyMatch(ContentPart::isMedia);
    }

    /**
     * 返回剥离媒体片段后的副本：每张图片替换为 {@link #IMAGE_PLACEHOLDER}，与文本片段按顺序拼接为纯文本消息。
     * 不含媒体时返回自身。用于在持久化对话历史时避免存储大体积 Base64 或过期签名链接。
     */
    public ChatMessage withoutMedia() {
        if (!hasMedia()) {
            return this;
        }
        List<String> segments = new ArrayList<>(parts.size());
        for (ContentPart part : parts) {
            if (part instanceof ContentPart.TextPart text) {
                segments.add(text.text());
            } else {
                segments.add(IMAGE_PLACEHOLDER);
            }
        }
        return user(String.join("\n", segments));
    }

    private static String joinText(List<ContentPart> parts) {
        StringBuilder builder = new StringBuilder();
        for (ContentPart part : parts) {
            if (part instanceof ContentPart.TextPart text) {
                if (!builder.isEmpty()) {
                    builder.append('\n');
                }
                builder.append(text.text());
            }
        }
        return builder.isEmpty() ? null : builder.toString();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static void requireNoToolFields(List<ToolCall> toolCalls, String toolCallId, Role role) {
        if (!toolCalls.isEmpty() || toolCallId != null) {
            throw new IllegalArgumentException(role + " message must not carry tool fields");
        }
    }

    /**
     * 消息角色。
     */
    public enum Role {
        /** 用户。 */
        USER,
        /** 模型。 */
        ASSISTANT,
        /** 工具执行结果。 */
        TOOL
    }
}
