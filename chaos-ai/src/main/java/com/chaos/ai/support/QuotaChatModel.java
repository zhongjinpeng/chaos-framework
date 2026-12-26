package com.chaos.ai.support;

import com.chaos.ai.AiException;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ModelInfo;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 在调用前检查、调用成功后累加 {@link TokenQuota}。包装在逻辑模型最外层（回退之外），无论最终由哪个模型完成都计入。
 *
 * <p>流式调用被取消、输出一部分后失败，等待结果时线程被中断，或厂商没有返回用量时，厂商仍会计费：
 * 此时按请求与已收到的内容用 {@link TokenEstimator} 估算后计入，避免绕过配额。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class QuotaChatModel implements ChatModel {

    private final ChatModel delegate;
    private final TokenQuota quota;

    public QuotaChatModel(ChatModel delegate, TokenQuota quota) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.quota = Objects.requireNonNull(quota, "quota");
    }

    @Override
    public ModelInfo info() {
        return delegate.info();
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        CallContext context = CallContext.capture();
        quota.check(context, delegate.info().provider());
        ChatResponse response;
        try {
            response = delegate.chat(request);
        } catch (AiException e) {
            // 计入时先清除中断标记，否则访问 Redis 会立即失败
            if (Thread.interrupted()) {
                try {
                    quota.record(context, TokenEstimator.estimate(request, "").totalTokens());
                } finally {
                    Thread.currentThread().interrupt();
                }
            }
            throw e;
        }
        quota.record(context, TokenEstimator.usageOf(request, response).totalTokens());
        return response;
    }

    @Override
    public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
        CallContext context = CallContext.capture();
        quota.check(context, delegate.info().provider());
        AtomicLong received = new AtomicLong();
        ChatStreamHandle handle = delegate.stream(request, new ChatStreamListener() {
            @Override
            public void onText(String delta) {
                received.addAndGet(TokenEstimator.quarterTokens(delta));
                listener.onText(delta);
            }

            @Override
            public void onReasoning(String delta) {
                received.addAndGet(TokenEstimator.quarterTokens(delta));
                listener.onReasoning(delta);
            }

            @Override
            public void onComplete(ChatResponse response) {
                listener.onComplete(response);
            }

            @Override
            public void onError(AiException error) {
                listener.onError(error);
            }
        });
        handle.completion().whenComplete((response, error) -> {
            if (response != null) {
                quota.record(context, TokenEstimator.usageOf(request, response).totalTokens());
            } else if (handle.completion().isCancelled() || received.get() > 0) {
                quota.record(context, (TokenEstimator.quarterTokens(request) + received.get() + 3) / 4);
            }
        });
        return handle;
    }
}
