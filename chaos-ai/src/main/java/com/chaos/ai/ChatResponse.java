package com.chaos.ai;

import java.util.List;
import java.util.Objects;

/**
 * 一次对话的完整结果。
 *
 * @param text         回复文本，只有工具调用时为空串
 * @param reasoning    推理过程文本（DeepSeek、通义千问等推理模型返回），没有时为空串；不应展示给终端用户以外的系统
 * @param toolCalls    工具调用，{@link #finishReason()} 为 {@link FinishReason#TOOL_CALLS} 时非空
 * @param finishReason 停止原因
 * @param usage        token 用量
 * @param modelId      厂商实际使用的模型 ID
 * @param providerPayload 厂商原始内容，需要回放时由适配器填充，见 {@link ProviderPayload}
 * @author Michael
 * @since 4.1.0
 */
public record ChatResponse(String text, String reasoning, List<ToolCall> toolCalls, FinishReason finishReason,
                           TokenUsage usage, String modelId, ProviderPayload providerPayload) {

    public ChatResponse {
        text = text == null ? "" : text;
        reasoning = reasoning == null ? "" : reasoning;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        finishReason = finishReason == null ? FinishReason.OTHER : finishReason;
        usage = usage == null ? TokenUsage.EMPTY : usage;
        Objects.requireNonNull(modelId, "modelId");
    }

    public ChatResponse(String text, String reasoning, List<ToolCall> toolCalls, FinishReason finishReason,
                        TokenUsage usage, String modelId) {
        this(text, reasoning, toolCalls, finishReason, usage, modelId, null);
    }

    /**
     * 是否需要调用方执行工具后继续对话。
     */
    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }

    /**
     * 转成可追加回对话历史的助手消息，厂商原始内容一并带上。
     */
    public ChatMessage toMessage() {
        return ChatMessage.assistant(text.isEmpty() ? null : text, toolCalls, providerPayload);
    }
}
