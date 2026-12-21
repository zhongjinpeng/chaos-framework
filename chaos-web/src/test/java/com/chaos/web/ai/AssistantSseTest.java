package com.chaos.web.ai;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ContentPart;
import com.chaos.ai.FinishReason;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.ModelInfo;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.assistant.AssistantReply;
import com.chaos.ai.assistant.ChatAssistant;
import com.chaos.ai.assistant.PendingToolCall;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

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

    @Test
    void multimodalStreamOverloadsShouldForwardPartsAndReasoning() throws Exception {
        AtomicReference<ChatRequest> captured = new AtomicReference<>();
        ChatModel stub = new ChatModel() {
            @Override
            public ModelInfo info() {
                return new ModelInfo("vl", "p", "m", new ModelCapabilities(true, true, true, 0));
            }

            @Override
            public ChatResponse chat(ChatRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
                captured.set(request);
                ChatResponse reply = new ChatResponse("ok", "think", List.of(), FinishReason.STOP, TokenUsage.EMPTY, "m");
                listener.onReasoning("think");
                listener.onText("ok");
                listener.onComplete(reply);
                return new ChatStreamHandle() {
                    @Override
                    public void cancel() {
                    }

                    @Override
                    public CompletableFuture<ChatResponse> completion() {
                        return CompletableFuture.completedFuture(reply);
                    }
                };
            }
        };
        ChatAssistant assistant = ChatAssistant.builder(stub).name("test").build();
        ContentPart.ImageDataPart image = ContentPart.imageData("image/png", "AQID");

        var emitter = AssistantSse.stream(assistant, "s1", "看图", List.of(image));
        assertThat(emitter.getTimeout()).isEqualTo(AssistantSse.DEFAULT_TIMEOUT.toMillis());
        long deadline = System.currentTimeMillis() + 5_000;
        while (captured.get() == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(captured.get()).isNotNull();
        assertThat(captured.get().messages().getFirst().parts())
                .containsExactly(ContentPart.text("看图"), image);

        var imageOnlyEmitter = AssistantSse.stream(assistant, "s2", List.of(image));
        assertThat(imageOnlyEmitter).isNotNull();
    }
}
