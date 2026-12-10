package com.chaos.ai.openai;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.ToolCall;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.databind.JsonNode;

/**
 * 解析 OpenAI 兼容的 SSE 流并汇总结果。
 *
 * <p>每个 {@code data:} 行是一个完整的 JSON chunk，{@code data: [DONE]} 表示结束。工具调用的参数按
 * {@code index} 分片到达，在这里拼接。流在 {@code [DONE]} 之前断开、且尚未收到停止原因时视为异常截断。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
final class OpenAiStreamSubscriber implements Flow.Subscriber<String> {

    private static final int MAX_RAW_CHARS = 64 * 1024;

    private final OpenAiCompatibleOptions options;
    private final OpenAiCompatibleCodec codec;
    private final ChatStreamListener listener;
    private final CompletableFuture<ChatResponse> completion = new CompletableFuture<>();
    private final AtomicBoolean terminated = new AtomicBoolean();
    private final StringBuilder text = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    private final StringBuilder raw = new StringBuilder();
    private final Map<Integer, ToolCallBuilder> toolCalls = new TreeMap<>();
    private volatile Flow.Subscription subscription;
    private volatile long lastActivityNanos = System.nanoTime();
    private volatile boolean cancelled;
    private TokenUsage usage = TokenUsage.EMPTY;
    private String finishReason;
    private String modelId;
    private boolean receivedEvent;

    OpenAiStreamSubscriber(OpenAiCompatibleOptions options, OpenAiCompatibleCodec codec, ChatStreamListener listener) {
        this.options = options;
        this.codec = codec;
        this.listener = listener;
        this.modelId = options.modelId();
    }

    CompletableFuture<ChatResponse> completion() {
        return completion;
    }

    long lastActivityNanos() {
        return lastActivityNanos;
    }

    boolean isTerminated() {
        return terminated.get();
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
        this.subscription = subscription;
        if (cancelled || terminated.get()) {
            subscription.cancel();
            return;
        }
        subscription.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(String line) {
        lastActivityNanos = System.nanoTime();
        if (terminated.get()) {
            return;
        }
        try {
            handleLine(line);
        } catch (AiException e) {
            fail(e);
        } catch (RuntimeException e) {
            fail(new AiException(AiErrorCode.AI_PROVIDER_ERROR, options.provider(), 200,
                    "invalid stream chunk: " + e.getMessage(), e));
        }
    }

    @Override
    public void onError(Throwable throwable) {
        fail(OpenAiCompatibleChatModel.transportError(options.provider(), throwable));
    }

    @Override
    public void onComplete() {
        if (!receivedEvent) {
            // 没有任何 SSE 事件：上游按普通 JSON 返回了错误（部分厂商出错时仍是 200）
            fail(codec.error(200, raw.toString().getBytes(StandardCharsets.UTF_8)));
            return;
        }
        if (finishReason == null) {
            fail(new AiException(AiErrorCode.AI_UNAVAILABLE, options.provider(), 200,
                    "stream ended before a finish reason was received", null));
            return;
        }
        complete();
    }

    /**
     * 调用方取消：断开连接，之后不再回调。
     */
    void cancel() {
        cancelled = true;
        if (terminated.compareAndSet(false, true)) {
            completion.cancel(false);
        }
        Flow.Subscription current = subscription;
        if (current != null) {
            current.cancel();
        }
    }

    /**
     * HTTP 层失败（非 2xx 状态、连接错误、空闲超时）。
     */
    void fail(AiException error) {
        if (!terminated.compareAndSet(false, true)) {
            return;
        }
        Flow.Subscription current = subscription;
        if (current != null) {
            current.cancel();
        }
        completion.completeExceptionally(error);
        if (!cancelled) {
            listener.onError(error);
        }
    }

    private void handleLine(String line) {
        if (line.isEmpty() || line.startsWith(":") || line.startsWith("event:") || line.startsWith("id:")
                || line.startsWith("retry:")) {
            return;
        }
        if (!line.startsWith("data:")) {
            if (raw.length() < MAX_RAW_CHARS) {
                raw.append(line, 0, Math.min(line.length(), MAX_RAW_CHARS - raw.length())).append('\n');
            }
            return;
        }
        receivedEvent = true;
        String data = line.substring(5).strip();
        if ("[DONE]".equals(data)) {
            if (finishReason == null) {
                finishReason = "stop";
            }
            complete();
            return;
        }
        JsonNode chunk = codec.readTree(data.getBytes(StandardCharsets.UTF_8));
        if (chunk.has("error")) {
            throw codec.error(200, data.getBytes(StandardCharsets.UTF_8));
        }
        String chunkModel = OpenAiCompatibleCodec.text(chunk.path("model"));
        if (chunkModel != null && !chunkModel.isEmpty()) {
            modelId = chunkModel;
        }
        if (chunk.path("usage").isObject()) {
            usage = codec.usage(chunk.path("usage"));
        }
        JsonNode choices = chunk.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            return;
        }
        JsonNode choice = choices.get(0);
        JsonNode delta = choice.path("delta");
        String reasoningDelta = OpenAiCompatibleCodec.text(delta.path("reasoning_content"));
        if (reasoningDelta == null) {
            reasoningDelta = OpenAiCompatibleCodec.text(delta.path("reasoning"));
        }
        if (reasoningDelta != null && !reasoningDelta.isEmpty()) {
            reasoning.append(reasoningDelta);
            listener.onReasoning(reasoningDelta);
        }
        String contentDelta = OpenAiCompatibleCodec.text(delta.path("content"));
        if (contentDelta != null && !contentDelta.isEmpty()) {
            text.append(contentDelta);
            listener.onText(contentDelta);
        }
        JsonNode calls = delta.path("tool_calls");
        if (calls.isArray()) {
            int position = 0;
            for (JsonNode call : calls) {
                int index = call.path("index").isNumber() ? call.path("index").asInt() : position;
                toolCalls.computeIfAbsent(index, ToolCallBuilder::new).append(call);
                position++;
            }
        }
        String reason = OpenAiCompatibleCodec.text(choice.path("finish_reason"));
        if (reason != null && !reason.isEmpty()) {
            finishReason = reason;
        }
    }

    private void complete() {
        if (terminated.get()) {
            return;
        }
        ChatResponse response;
        try {
            List<ToolCall> calls = new ArrayList<>();
            for (ToolCallBuilder builder : toolCalls.values()) {
                calls.add(builder.build(options.provider()));
            }
            response = new ChatResponse(text.toString(), reasoning.toString(), calls,
                    OpenAiCompatibleCodec.finishReason(finishReason, !calls.isEmpty()), usage, modelId);
        } catch (AiException e) {
            fail(e);
            return;
        }
        if (!terminated.compareAndSet(false, true)) {
            return;
        }
        Flow.Subscription current = subscription;
        if (current != null) {
            current.cancel();
        }
        completion.complete(response);
        if (!cancelled) {
            listener.onComplete(response);
        }
    }

    /**
     * 拼接分片到达的工具调用。
     */
    private static final class ToolCallBuilder {

        private final int index;
        private final StringBuilder arguments = new StringBuilder();
        private String id;
        private String name;

        ToolCallBuilder(int index) {
            this.index = index;
        }

        void append(JsonNode call) {
            String callId = OpenAiCompatibleCodec.text(call.path("id"));
            if (callId != null && !callId.isEmpty()) {
                id = callId;
            }
            JsonNode function = call.path("function");
            String callName = OpenAiCompatibleCodec.text(function.path("name"));
            if (callName != null && !callName.isEmpty()) {
                name = callName;
            }
            String args = OpenAiCompatibleCodec.text(function.path("arguments"));
            if (args != null) {
                arguments.append(args);
            }
        }

        ToolCall build(String provider) {
            if (name == null) {
                throw new AiException(AiErrorCode.AI_PROVIDER_ERROR, provider, 200,
                        "stream tool call #" + index + " has no name", null);
            }
            return new ToolCall(id == null ? "call_" + index : id, name, arguments.toString());
        }
    }
}
