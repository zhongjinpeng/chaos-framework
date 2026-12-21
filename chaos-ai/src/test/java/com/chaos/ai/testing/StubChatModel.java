package com.chaos.ai.testing;

import com.chaos.ai.AiException;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.FinishReason;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.ModelInfo;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.ToolCall;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * 按脚本返回结果的模型桩：每次调用取下一个动作；流式调用同步回调。
 */
public final class StubChatModel implements ChatModel {

    private final ModelInfo info;
    private final Deque<Function<ChatRequest, Object>> script = new ArrayDeque<>();
    public final List<ChatRequest> requests = new ArrayList<>();
    public volatile boolean cancelled;

    public StubChatModel(String name, ModelCapabilities capabilities) {
        this.info = new ModelInfo(name, name + "-provider", name + "-id", capabilities);
    }

    public StubChatModel(String name) {
        this(name, ModelCapabilities.DEFAULT);
    }

    /**
     * 下一次调用返回文本（流式时拆成单字符输出），用量 10/5。
     */
    public StubChatModel thenReply(String text) {
        script.add(request -> new ChatResponse(text, "", List.of(), FinishReason.STOP,
                new TokenUsage(10, 5, 0), info.modelId()));
        return this;
    }

    /**
     * 下一次调用返回推理过程与文本（流式时均拆成单字符输出），用量 10/5。
     */
    public StubChatModel thenReasoningReply(String reasoning, String text) {
        script.add(request -> new ChatResponse(text, reasoning, List.of(), FinishReason.STOP,
                new TokenUsage(10, 5, 0), info.modelId()));
        return this;
    }

    /**
     * 下一次调用返回工具调用（可带一段文本）。
     */
    public StubChatModel thenToolCalls(String text, ToolCall... calls) {
        script.add(request -> new ChatResponse(text, "", List.of(calls), FinishReason.TOOL_CALLS,
                new TokenUsage(10, 5, 0), info.modelId()));
        return this;
    }

    /**
     * 下一次调用失败。流式调用时先输出 {@code emittedBeforeError} 再回调错误。
     */
    public StubChatModel thenFail(AiException error, String emittedBeforeError) {
        script.add(request -> new Failure(error, emittedBeforeError));
        return this;
    }

    /**
     * 下一次流式调用挂起，直到被取消。
     */
    public StubChatModel thenHang() {
        script.add(request -> Hang.INSTANCE);
        return this;
    }

    @Override
    public ModelInfo info() {
        return info;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        requests.add(request);
        Object next = next(request);
        if (next instanceof Failure failure) {
            throw failure.error;
        }
        return (ChatResponse) next;
    }

    @Override
    public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
        requests.add(request);
        Object next = next(request);
        CompletableFuture<ChatResponse> completion = new CompletableFuture<>();
        ChatStreamHandle handle = new ChatStreamHandle() {
            @Override
            public void cancel() {
                cancelled = true;
                completion.cancel(false);
            }

            @Override
            public CompletableFuture<ChatResponse> completion() {
                return completion;
            }
        };
        if (next instanceof Hang) {
            return handle;
        }
        if (next instanceof Failure failure) {
            if (failure.emitted != null) {
                listener.onText(failure.emitted);
            }
            listener.onError(failure.error);
            completion.completeExceptionally(failure.error);
            return handle;
        }
        ChatResponse response = (ChatResponse) next;
        if (response.reasoning() != null && !response.reasoning().isEmpty()) {
            response.reasoning().chars().forEach(c -> listener.onReasoning(String.valueOf((char) c)));
        }
        response.text().chars().forEach(c -> listener.onText(String.valueOf((char) c)));
        listener.onComplete(response);
        completion.complete(response);
        return handle;
    }

    private Object next(ChatRequest request) {
        Function<ChatRequest, Object> action = script.poll();
        if (action == null) {
            throw new IllegalStateException("no scripted response left for " + info.name());
        }
        return action.apply(request);
    }

    private record Failure(AiException error, String emitted) {
    }

    private enum Hang {
        INSTANCE
    }
}
