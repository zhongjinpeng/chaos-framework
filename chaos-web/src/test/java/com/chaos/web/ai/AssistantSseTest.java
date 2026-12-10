package com.chaos.web.ai;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.FinishReason;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.assistant.AssistantReply;
import com.chaos.ai.assistant.PendingToolCall;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AssistantSseTest {

    @Test
    void donePayloadShouldExposePendingToolCalls() {
        PendingToolCall pending = new PendingToolCall("c1", "cancel", "{\"orderNo\":\"1\"}", "取消订单");
        var data = AssistantSse.done(new AssistantReply("确认取消吗？", FinishReason.TOOL_CALLS,
                new TokenUsage(1, 2, 0), List.of(pending)));

        assertThat(data).containsEntry("text", "确认取消吗？").containsEntry("finishReason", "TOOL_CALLS")
                .containsEntry("pendingToolCalls", List.of(pending));
    }

    @Test
    void errorPayloadShouldNotLeakUnexpectedExceptions() {
        assertThat(AssistantSse.error(new AiException(AiErrorCode.AI_RATE_LIMITED, "p", "secret detail")))
                .containsEntry("code", "AI_RATE_LIMITED")
                .doesNotContainValue("secret detail");
        assertThat(AssistantSse.error(new RuntimeException("password=1")))
                .containsEntry("message", "assistant failed");
    }

    @Test
    void emitterShouldUseGivenTimeout() {
        var emitter = AssistantSse.emit(AssistantSse.DEFAULT_TIMEOUT, listener -> new com.chaos.ai.assistant.AssistantStream() {
            @Override
            public void cancel() {
            }

            @Override
            public java.util.concurrent.CompletableFuture<AssistantReply> completion() {
                return new java.util.concurrent.CompletableFuture<>();
            }
        });
        assertThat(emitter.getTimeout()).isEqualTo(AssistantSse.DEFAULT_TIMEOUT.toMillis());
    }
}
