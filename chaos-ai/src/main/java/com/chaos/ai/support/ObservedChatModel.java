package com.chaos.ai.support;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ModelInfo;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;

/**
 * 调用结束后通知 {@link AiCallListener}（指标、审计等）。包装在具体厂商模型外层，回退时每次尝试都会被记录。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class ObservedChatModel implements ChatModel {

    private static final System.Logger LOGGER = System.getLogger(ObservedChatModel.class.getName());

    private final ChatModel delegate;
    private final List<AiCallListener> listeners;
    private final Clock clock;
    private final ModelPrice price;

    public ObservedChatModel(ChatModel delegate, List<? extends AiCallListener> listeners) {
        this(delegate, listeners, Clock.systemUTC());
    }

    public ObservedChatModel(ChatModel delegate, List<? extends AiCallListener> listeners, Clock clock) {
        this(delegate, listeners, clock, null);
    }

    /**
     * @param price 模型单价，用于计算每次调用的费用；{@code null} 表示不计算
     * @since 4.4.0
     */
    public ObservedChatModel(ChatModel delegate, List<? extends AiCallListener> listeners, Clock clock,
                             ModelPrice price) {
        this.price = price;
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.listeners = List.copyOf(listeners);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public ModelInfo info() {
        return delegate.info();
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        CallContext context = CallContext.capture();
        long start = System.nanoTime();
        try {
            ChatResponse response = delegate.chat(request);
            publish(request, false, context, start, response, null);
            return response;
        } catch (AiException e) {
            publish(request, false, context, start, null, e);
            throw e;
        }
    }

    @Override
    public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
        CallContext context = CallContext.capture();
        long start = System.nanoTime();
        ChatStreamHandle handle;
        try {
            handle = delegate.stream(request, listener);
        } catch (AiException e) {
            publish(request, true, context, start, null, e);
            throw e;
        }
        handle.completion().whenComplete((response, error) -> publish(request, true, context, start, response, error));
        return handle;
    }

    private void publish(ChatRequest request, boolean stream, CallContext context, long start, ChatResponse response,
                         Throwable error) {
        if (listeners.isEmpty()) {
            return;
        }
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        AiCallEvent.Outcome outcome;
        if (cause == null) {
            outcome = AiCallEvent.Outcome.SUCCESS;
        } else if (cause instanceof CancellationException) {
            outcome = AiCallEvent.Outcome.CANCELLED;
        } else {
            outcome = AiCallEvent.Outcome.FAILURE;
        }
        ModelInfo info = delegate.info();
        AiCallEvent event = new AiCallEvent(info.name(), info.provider(),
                response != null ? response.modelId() : info.modelId(), stream, outcome,
                cause instanceof AiException aiException ? aiException.aiErrorCode()
                        : outcome == AiCallEvent.Outcome.FAILURE ? AiErrorCode.AI_PROVIDER_ERROR : null,
                response != null ? response.finishReason() : null,
                response != null ? response.usage() : null,
                Duration.ofNanos(System.nanoTime() - start),
                context.tenantId(), context.userId(), context.traceId(), clock.instant(),
                price != null && response != null && response.usage().totalTokens() > 0
                        ? price.cost(response.usage()) : null,
                request.promptRef());
        for (AiCallListener listener : listeners) {
            try {
                listener.onCall(event);
            } catch (RuntimeException e) {
                LOGGER.log(System.Logger.Level.WARNING, "AI call listener " + listener.getClass().getName()
                        + " failed", e);
            }
        }
    }
}
