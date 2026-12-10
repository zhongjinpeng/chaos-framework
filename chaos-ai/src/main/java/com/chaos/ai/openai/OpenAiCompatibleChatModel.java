package com.chaos.ai.openai;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ModelInfo;
import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * OpenAI 兼容接口（{@code /chat/completions}）的 {@link ChatModel} 实现。
 *
 * <p>用 JDK {@link HttpClient} 直接调用，不依赖任何厂商 SDK。约束：</p>
 * <ul>
 *     <li>不跟随重定向，避免 API Key 被转发到其它主机；</li>
 *     <li>非流式响应体有上限（{@link OpenAiCompatibleOptions#maxResponseBytes()}），错误响应最多读取 64 KiB；</li>
 *     <li>非流式请求整体受 {@code readTimeout} 约束，流式请求的两次数据间隔受 {@code streamIdleTimeout} 约束；</li>
 *     <li>请求发送前按 {@link com.chaos.ai.ModelCapabilities} 检查工具调用与流式支持。</li>
 * </ul>
 *
 * <p>不做重试：是否重试、是否切换备用模型由上层按 {@link AiException#retryable()} 决定。
 * 实例持有连接池，不再使用时调用 {@link #close()}。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public class OpenAiCompatibleChatModel implements ChatModel, AutoCloseable {

    private static final int MAX_ERROR_BYTES = 64 * 1024;

    private static final ScheduledExecutorService WATCHDOG = createWatchdog();

    private final OpenAiCompatibleOptions options;
    private final OpenAiCompatibleCodec codec;
    private final ModelInfo info;
    private final HttpClient httpClient;

    /**
     * 使用默认的 {@link HttpClient}（HTTP/1.1，不跟随重定向）。
     */
    public OpenAiCompatibleChatModel(OpenAiCompatibleOptions options) {
        this(options, HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Objects.requireNonNull(options, "options").connectTimeout())
                .build());
    }

    /**
     * 使用调用方提供的 {@link HttpClient}，例如需要自定义 TLS 或代理时。传入的客户端由 {@link #close()} 关闭。
     */
    public OpenAiCompatibleChatModel(OpenAiCompatibleOptions options, HttpClient httpClient) {
        this.options = Objects.requireNonNull(options, "options");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.codec = new OpenAiCompatibleCodec(options);
        this.info = new ModelInfo(options.modelName(), options.provider(), options.modelId(), options.capabilities());
    }

    @Override
    public ModelInfo info() {
        return info;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        Objects.requireNonNull(request, "request");
        checkCapabilities(request, false);
        HttpRequest httpRequest = newRequest(codec.encode(request, false), "application/json");
        CompletableFuture<HttpResponse<byte[]>> future = httpClient.sendAsync(httpRequest,
                response -> new BoundedBodySubscriber(
                        response.statusCode() >= 400 ? MAX_ERROR_BYTES : options.maxResponseBytes(),
                        response.statusCode() >= 400));
        HttpResponse<byte[]> response;
        try {
            response = future.get(options.readTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new AiException(AiErrorCode.AI_TIMEOUT, options.provider(), 0,
                    "no complete response within " + options.readTimeout(), e);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new AiException(AiErrorCode.AI_UNAVAILABLE, options.provider(), 0, "interrupted", e);
        } catch (ExecutionException e) {
            throw transportError(options.provider(), e.getCause());
        }
        if (response.statusCode() >= 400) {
            throw codec.error(response.statusCode(), response.body());
        }
        return codec.decode(response.body());
    }

    @Override
    public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(listener, "listener");
        checkCapabilities(request, true);
        OpenAiStreamSubscriber subscriber = new OpenAiStreamSubscriber(options, codec, listener);
        HttpRequest httpRequest = newRequest(codec.encode(request, true), "text/event-stream");
        CompletableFuture<HttpResponse<Void>> future = httpClient.sendAsync(httpRequest, response -> {
            if (response.statusCode() >= 400) {
                int status = response.statusCode();
                return HttpResponse.BodySubscribers.mapping(new BoundedBodySubscriber(MAX_ERROR_BYTES, true),
                        body -> {
                            subscriber.fail(codec.error(status, body));
                            return null;
                        });
            }
            return HttpResponse.BodySubscribers.fromLineSubscriber(subscriber);
        });
        future.whenComplete((response, error) -> {
            if (error != null) {
                subscriber.fail(transportError(options.provider(), error));
            }
        });
        ScheduledFuture<?> idleCheck = scheduleIdleCheck(subscriber);
        subscriber.completion().whenComplete((response, error) -> idleCheck.cancel(false));
        CompletableFuture<ChatResponse> view = new CompletableFuture<>();
        subscriber.completion().whenComplete((response, error) -> {
            if (subscriber.completion().isCancelled()) {
                view.cancel(false);
            } else if (error != null) {
                view.completeExceptionally(error instanceof CompletionException && error.getCause() != null
                        ? error.getCause() : error);
            } else {
                view.complete(response);
            }
        });
        return new StreamHandle(subscriber, future, view);
    }

    /**
     * 关闭连接池。进行中的请求会被中断。
     */
    @Override
    public void close() {
        httpClient.shutdownNow();
    }

    /**
     * 把传输层异常映射为 {@link AiException}。
     */
    static AiException transportError(String provider, Throwable error) {
        Throwable cause = error;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof AiException aiException) {
            return aiException;
        }
        if (cause instanceof BoundedBodySubscriber.ResponseTooLargeException) {
            return new AiException(AiErrorCode.AI_PROVIDER_ERROR, provider, 200, cause.getMessage(), cause);
        }
        if (cause instanceof HttpConnectTimeoutException || cause instanceof ConnectException) {
            return new AiException(AiErrorCode.AI_UNAVAILABLE, provider, 0,
                    "cannot connect: " + cause.getClass().getSimpleName(), cause);
        }
        if (cause instanceof HttpTimeoutException) {
            return new AiException(AiErrorCode.AI_TIMEOUT, provider, 0, "response timed out", cause);
        }
        if (cause instanceof IOException || cause instanceof CancellationException) {
            return new AiException(AiErrorCode.AI_UNAVAILABLE, provider, 0,
                    "I/O failure: " + cause.getClass().getSimpleName() + ": " + cause.getMessage(), cause);
        }
        return new AiException(AiErrorCode.AI_PROVIDER_ERROR, provider, 0,
                cause.getClass().getSimpleName() + ": " + cause.getMessage(), cause);
    }

    private void checkCapabilities(ChatRequest request, boolean stream) {
        if (stream && !options.capabilities().streaming()) {
            throw new AiException(AiErrorCode.AI_CAPABILITY_UNSUPPORTED, options.provider(),
                    "model '" + options.modelName() + "' does not support streaming");
        }
        if (!request.tools().isEmpty() && !options.capabilities().tools()) {
            throw new AiException(AiErrorCode.AI_CAPABILITY_UNSUPPORTED, options.provider(),
                    "model '" + options.modelName() + "' does not support tool calls");
        }
    }

    private HttpRequest newRequest(byte[] body, String accept) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(options.chatCompletionsUri())
                .timeout(options.readTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", accept);
        for (Map.Entry<String, String> header : options.headers().entrySet()) {
            builder.header(header.getKey(), header.getValue());
        }
        if (options.apiKey() != null) {
            builder.header("Authorization", "Bearer " + options.apiKey());
        }
        return builder.POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
    }

    private ScheduledFuture<?> scheduleIdleCheck(OpenAiStreamSubscriber subscriber) {
        long idleNanos = options.streamIdleTimeout().toNanos();
        long periodMillis = Math.max(100, Math.min(1_000, options.streamIdleTimeout().toMillis() / 4));
        return WATCHDOG.scheduleWithFixedDelay(() -> {
            if (!subscriber.isTerminated() && System.nanoTime() - subscriber.lastActivityNanos() > idleNanos) {
                subscriber.fail(new AiException(AiErrorCode.AI_TIMEOUT, options.provider(), 0,
                        "no stream data within " + options.streamIdleTimeout(), null));
            }
        }, periodMillis, periodMillis, TimeUnit.MILLISECONDS);
    }

    private static ScheduledExecutorService createWatchdog() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "chaos-ai-stream-watchdog");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    /**
     * {@code view} 是完成信号的只读副本：调用方取消或完成它不会影响流本身，取消流请用 {@link #cancel()}。
     */
    private record StreamHandle(OpenAiStreamSubscriber subscriber, CompletableFuture<?> exchange,
                                CompletableFuture<ChatResponse> view) implements ChatStreamHandle {

        @Override
        public void cancel() {
            subscriber.cancel();
            exchange.cancel(true);
        }

        @Override
        public CompletableFuture<ChatResponse> completion() {
            return view;
        }
    }
}
