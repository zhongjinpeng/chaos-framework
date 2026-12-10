package com.chaos.ai.support;

import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ModelInfo;

import java.util.Objects;

/**
 * 在调用前检查、调用成功后累加 {@link TokenQuota}。包装在逻辑模型最外层（回退之外），无论最终由哪个模型完成都计入。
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
        ChatResponse response = delegate.chat(request);
        quota.record(context, response.usage().totalTokens());
        return response;
    }

    @Override
    public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
        CallContext context = CallContext.capture();
        quota.check(context, delegate.info().provider());
        ChatStreamHandle handle = delegate.stream(request, listener);
        handle.completion().thenAccept(response -> quota.record(context, response.usage().totalTokens()));
        return handle;
    }
}
