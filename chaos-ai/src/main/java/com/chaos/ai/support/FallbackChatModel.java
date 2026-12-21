package com.chaos.ai.support;

import com.chaos.ai.AiException;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ModelInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * 按顺序尝试多个模型：前一个抛出可重试错误（{@link AiException#retryable()}：限流、超时、不可用）时换下一个。
 *
 * <ul>
 *     <li>不支持请求所需能力（工具调用、流式、图片输入）的候选会被跳过。</li>
 *     <li>不可重试的错误（鉴权失败、内容审核未通过、请求错误）直接抛出，换模型解决不了。</li>
 *     <li>流式调用只在还没有向调用方输出任何内容时回退，避免把两个模型的回复拼在一起。</li>
 *     <li>{@link #info()} 返回首选模型的描述。</li>
 * </ul>
 *
 * <p>不同厂商之间回退时，助手消息中的 {@link com.chaos.ai.ProviderPayload} 会被备用模型忽略，
 * 对话仍可继续，但首选模型的推理内容不会带过去。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class FallbackChatModel implements ChatModel {

    private static final System.Logger LOGGER = System.getLogger(FallbackChatModel.class.getName());

    private final List<ChatModel> candidates;

    /**
     * @param candidates 候选模型，第一个为首选
     */
    public FallbackChatModel(List<? extends ChatModel> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            throw new IllegalArgumentException("candidates must not be empty");
        }
        this.candidates = List.copyOf(candidates);
    }

    @Override
    public ModelInfo info() {
        return candidates.getFirst().info();
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        List<ChatModel> usable = usable(request, false);
        AiException last = null;
        for (int i = 0; i < usable.size(); i++) {
            try {
                return usable.get(i).chat(request);
            } catch (AiException e) {
                if (!e.retryable() || i == usable.size() - 1) {
                    throw e;
                }
                last = e;
                logFallback(usable.get(i), usable.get(i + 1), e);
            }
        }
        throw last;
    }

    @Override
    public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
        Objects.requireNonNull(listener, "listener");
        FallbackStream stream = new FallbackStream(request, listener, usable(request, true));
        stream.start(0);
        return stream;
    }

    /**
     * 能处理该请求的候选；一个都没有时按首选模型的能力抛出错误。
     */
    private List<ChatModel> usable(ChatRequest request, boolean stream) {
        List<ChatModel> usable = new ArrayList<>(candidates.size());
        for (ChatModel candidate : candidates) {
            try {
                candidate.info().requireSupports(request, stream);
                usable.add(candidate);
            } catch (AiException e) {
                // 跳过能力不足的候选
            }
        }
        if (usable.isEmpty()) {
            candidates.getFirst().info().requireSupports(request, stream);
        }
        return usable;
    }

    private static void logFallback(ChatModel failed, ChatModel next, AiException error) {
        LOGGER.log(System.Logger.Level.WARNING, () -> "chat model '" + failed.info().name() + "' failed with "
                + error.aiErrorCode() + ", falling back to '" + next.info().name() + "'");
    }

    private static final class FallbackStream implements ChatStreamHandle {

        private final ChatRequest request;
        private final ChatStreamListener listener;
        private final List<ChatModel> usable;
        private final CompletableFuture<ChatResponse> completion = new CompletableFuture<>();
        private volatile ChatStreamHandle current;
        private volatile boolean emitted;
        private volatile boolean cancelled;

        FallbackStream(ChatRequest request, ChatStreamListener listener, List<ChatModel> usable) {
            this.request = request;
            this.listener = listener;
            this.usable = usable;
            completion.whenComplete((response, error) -> {
                if (completion.isCancelled()) {
                    cancel();
                }
            });
        }

        void start(int index) {
            if (cancelled) {
                return;
            }
            try {
                current = usable.get(index).stream(request, new AttemptListener(index));
                if (cancelled) {
                    current.cancel();
                }
            } catch (AiException e) {
                // 首次尝试同步失败且不能回退时直接抛给调用方，与单个模型的行为一致
                if (index == 0 && !(e.retryable() && usable.size() > 1)) {
                    throw e;
                }
                failed(index, e);
            }
        }

        private void failed(int index, AiException error) {
            if (cancelled) {
                return;
            }
            if (!emitted && error.retryable() && index + 1 < usable.size()) {
                logFallback(usable.get(index), usable.get(index + 1), error);
                start(index + 1);
                return;
            }
            try {
                listener.onError(error);
            } finally {
                completion.completeExceptionally(error);
            }
        }

        @Override
        public void cancel() {
            if (cancelled) {
                return;
            }
            cancelled = true;
            ChatStreamHandle attempt = current;
            if (attempt != null) {
                attempt.cancel();
            }
            completion.cancel(false);
        }

        @Override
        public CompletableFuture<ChatResponse> completion() {
            return completion;
        }

        private final class AttemptListener implements ChatStreamListener {

            private final int index;

            AttemptListener(int index) {
                this.index = index;
            }

            @Override
            public void onText(String delta) {
                emitted = true;
                listener.onText(delta);
            }

            @Override
            public void onReasoning(String delta) {
                emitted = true;
                listener.onReasoning(delta);
            }

            @Override
            public void onComplete(ChatResponse response) {
                try {
                    listener.onComplete(response);
                } finally {
                    completion.complete(response);
                }
            }

            @Override
            public void onError(AiException error) {
                failed(index, error);
            }
        }
    }
}
