package com.chaos.ai.anthropic;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.Timeout;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.helpers.MessageAccumulator;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.RawContentBlockDelta;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ModelInfo;

import java.time.Duration;
import java.util.Iterator;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于官方 {@code anthropic-java} SDK 的 Claude 对话模型。
 *
 * <ul>
 *     <li>同步与流式调用都走 Messages API 的流式接口，长时间推理不会被 HTTP 空闲超时打断；
 *     同步调用整体受 {@link AnthropicOptions#readTimeout()} 约束。</li>
 *     <li>流式读取在虚拟线程上进行，回调按顺序在该线程上执行。</li>
 *     <li>返回的 {@link ChatResponse#providerPayload()} 保存了完整的助手消息（含 thinking 块与签名），
 *     通过 {@link ChatResponse#toMessage()} 追加回对话后会原样回放，满足工具调用循环中推理内容必须带回的要求。</li>
 *     <li>SDK 自身的重试关闭（{@code maxRetries=0}），是否重试或切换模型由调用方或
 *     {@link com.chaos.ai.support.FallbackChatModel} 根据 {@link AiException#retryable()} 决定。</li>
 *     <li>拒答（{@code stop_reason=refusal}）以 {@link com.chaos.ai.FinishReason#CONTENT_FILTER} 返回，不抛异常。</li>
 * </ul>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class AnthropicChatModel implements ChatModel, AutoCloseable {

    /** SDK 单次调用的上限；同步调用另有 {@link AnthropicOptions#readTimeout()}，流式调用靠空闲超时兜底。 */
    private static final Duration REQUEST_CEILING = Duration.ofHours(1);

    private static final ChatStreamListener IGNORE = new ChatStreamListener() {
        @Override
        public void onText(String delta) {
        }

        @Override
        public void onComplete(ChatResponse response) {
        }

        @Override
        public void onError(AiException error) {
        }
    };

    private final AnthropicOptions options;
    private final ModelInfo info;
    private final AnthropicCodec codec;
    private final AnthropicClient client;

    public AnthropicChatModel(AnthropicOptions options) {
        this(options, newClient(options));
    }

    AnthropicChatModel(AnthropicOptions options, AnthropicClient client) {
        this.options = Objects.requireNonNull(options, "options");
        this.client = Objects.requireNonNull(client, "client");
        this.info = new ModelInfo(options.modelName(), options.provider(), options.modelId(), options.capabilities());
        this.codec = new AnthropicCodec(options);
    }

    private static AnthropicClient newClient(AnthropicOptions options) {
        AnthropicOkHttpClient.Builder builder = AnthropicOkHttpClient.builder()
                .apiKey(options.apiKey())
                .maxRetries(0)
                .timeout(Timeout.builder()
                        .connect(options.connectTimeout())
                        .read(options.streamIdleTimeout())
                        .write(options.streamIdleTimeout())
                        .request(REQUEST_CEILING)
                        .build());
        if (options.baseUrl() != null) {
            String base = options.baseUrl().toString();
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            builder.baseUrl(base);
        }
        options.headers().forEach(builder::putHeader);
        return builder.build();
    }

    @Override
    public ModelInfo info() {
        return info;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        info.requireSupports(request, false);
        Run run = start(codec.encode(request), IGNORE);
        try {
            return run.completion.get(options.readTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            run.cancel();
            throw new AiException(AiErrorCode.AI_TIMEOUT, options.provider(), 0,
                    "no complete response within " + options.readTimeout(), e);
        } catch (InterruptedException e) {
            run.cancel();
            Thread.currentThread().interrupt();
            throw new AiException(AiErrorCode.AI_UNAVAILABLE, options.provider(), 0, "interrupted", e);
        } catch (ExecutionException e) {
            throw codec.error(e);
        }
    }

    @Override
    public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
        Objects.requireNonNull(listener, "listener");
        info.requireSupports(request, true);
        return start(codec.encode(request), listener);
    }

    private Run start(MessageCreateParams params, ChatStreamListener listener) {
        Run run = new Run(listener);
        run.thread = Thread.ofVirtual().name("chaos-ai-anthropic-" + options.modelName())
                .unstarted(() -> run.execute(params));
        run.thread.start();
        return run;
    }

    @Override
    public void close() {
        client.close();
    }

    /**
     * 一次流式调用。{@code onComplete} 与 {@code onError} 恰好调用一个，取消后都不再调用。
     */
    private final class Run implements ChatStreamHandle {

        private final ChatStreamListener listener;
        private final CompletableFuture<ChatResponse> completion = new CompletableFuture<>();
        private final AtomicBoolean terminated = new AtomicBoolean();
        private volatile boolean cancelled;
        private volatile StreamResponse<RawMessageStreamEvent> response;
        private volatile Thread thread;

        Run(ChatStreamListener listener) {
            this.listener = listener;
            // 调用方直接取消完成信号时，同样断开连接
            completion.whenComplete((result, error) -> {
                if (completion.isCancelled()) {
                    cancel();
                }
            });
        }

        void execute(MessageCreateParams params) {
            MessageAccumulator accumulator = MessageAccumulator.create();
            boolean stopped = false;
            try (StreamResponse<RawMessageStreamEvent> stream = client.messages().createStreaming(params)) {
                response = stream;
                if (cancelled) {
                    return;
                }
                Iterator<RawMessageStreamEvent> events = stream.stream().iterator();
                while (!cancelled && events.hasNext()) {
                    RawMessageStreamEvent event = events.next();
                    accumulator.accumulate(event);
                    event.contentBlockDelta().ifPresent(delta -> deliver(delta.delta()));
                    stopped |= event.messageStop().isPresent();
                }
                if (cancelled) {
                    return;
                }
                if (!stopped) {
                    fail(new AiException(AiErrorCode.AI_UNAVAILABLE, options.provider(), 200,
                            "stream ended before message_stop", null));
                    return;
                }
                complete(codec.decode(accumulator.message()));
            } catch (Throwable throwable) {
                if (!cancelled) {
                    fail(codec.error(throwable));
                }
            }
        }

        private void deliver(RawContentBlockDelta delta) {
            delta.text().ifPresent(text -> {
                if (!text.text().isEmpty()) {
                    listener.onText(text.text());
                }
            });
            delta.thinking().ifPresent(thinking -> {
                if (!thinking.thinking().isEmpty()) {
                    listener.onReasoning(thinking.thinking());
                }
            });
        }

        private void complete(ChatResponse result) {
            if (terminated.compareAndSet(false, true)) {
                try {
                    listener.onComplete(result);
                } finally {
                    completion.complete(result);
                }
            }
        }

        private void fail(AiException error) {
            if (terminated.compareAndSet(false, true)) {
                try {
                    listener.onError(error);
                } finally {
                    completion.completeExceptionally(error);
                }
            }
        }

        @Override
        public void cancel() {
            if (cancelled) {
                return;
            }
            cancelled = true;
            terminated.set(true);
            completion.cancel(false);
            StreamResponse<RawMessageStreamEvent> current = response;
            if (current != null) {
                current.close();
            }
            Thread worker = thread;
            if (worker != null && worker != Thread.currentThread()) {
                worker.interrupt();
            }
        }

        @Override
        public CompletableFuture<ChatResponse> completion() {
            return completion;
        }
    }
}
