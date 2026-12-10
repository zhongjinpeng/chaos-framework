package com.chaos.ai.assistant;

import com.chaos.ai.FinishReason;
import com.chaos.ai.TokenUsage;

import java.util.List;

/**
 * 助手一轮对话的结果。
 *
 * @param text             最后一次模型回复的文本
 * @param finishReason     最后一次模型回复的停止原因
 * @param usage            本轮全部模型调用的 token 用量合计
 * @param pendingToolCalls 等待用户确认的工具调用，非空时对话暂停，调用 {@code confirm} 继续
 * @author Michael
 * @since 4.1.0
 */
public record AssistantReply(String text, FinishReason finishReason, TokenUsage usage,
                             List<PendingToolCall> pendingToolCalls) {

    public AssistantReply {
        text = text == null ? "" : text;
        finishReason = finishReason == null ? FinishReason.OTHER : finishReason;
        usage = usage == null ? TokenUsage.EMPTY : usage;
        pendingToolCalls = pendingToolCalls == null ? List.of() : List.copyOf(pendingToolCalls);
    }

    /**
     * 是否在等待用户确认工具调用。
     */
    public boolean awaitingConfirmation() {
        return !pendingToolCalls.isEmpty();
    }
}
