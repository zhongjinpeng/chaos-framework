package com.chaos.ai;

import java.util.List;
import java.util.Objects;

/**
 * 一条对话消息。系统提示词不放在消息里，见 {@link ChatRequest#system()}。
 *
 * @param role       角色
 * @param content    文本内容；助手消息只包含工具调用时可以为 {@code null}
 * @param toolCalls  助手消息发起的工具调用，其它角色为空列表
 * @param toolCallId 工具结果消息对应的调用 ID，其它角色为 {@code null}
 * @param providerPayload 厂商原始内容，仅助手消息可能携带，见 {@link ProviderPayload}
 * @author Michael
 * @since 4.1.0
 */
public record ChatMessage(Role role, String content, List<ToolCall> toolCalls, String toolCallId,
                          ProviderPayload providerPayload) {

    public ChatMessage {
        Objects.requireNonNull(role, "role");
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        switch (role) {
            case USER -> {
                requireText(content, "user message content");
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
        this(role, content, toolCalls, toolCallId, null);
    }

    /**
     * 用户消息。
     */
    public static ChatMessage user(String content) {
        return new ChatMessage(Role.USER, content, List.of(), null);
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
