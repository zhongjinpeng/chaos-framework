package com.chaos.ai.support;

import com.chaos.ai.AiException;
import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ContentPart;
import com.chaos.ai.ModelInfo;
import com.chaos.ai.ToolCall;
import com.chaos.ai.ToolSpec;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 在调用前检查、调用成功后累加 {@link TokenQuota}。包装在逻辑模型最外层（回退之外），无论最终由哪个模型完成都计入。
 *
 * <p>流式调用被取消，或输出一部分后失败时，厂商通常不返回用量但仍会计费：此时按请求与已收到的内容估算后计入，
 * 避免提前断开绕过配额。估算规则为 ASCII 每 4 个字符、其它字符每个计 1 个 token，每张图片计 1000 个。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class QuotaChatModel implements ChatModel {

    private static final long IMAGE_QUARTER_TOKENS = 4_000;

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
        AtomicLong received = new AtomicLong();
        ChatStreamHandle handle = delegate.stream(request, new ChatStreamListener() {
            @Override
            public void onText(String delta) {
                received.addAndGet(quarterTokens(delta));
                listener.onText(delta);
            }

            @Override
            public void onReasoning(String delta) {
                received.addAndGet(quarterTokens(delta));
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
                quota.record(context, response.usage().totalTokens());
            } else if (handle.completion().isCancelled() || received.get() > 0) {
                quota.record(context, (requestQuarterTokens(request) + received.get() + 3) / 4);
            }
        });
        return handle;
    }

    private static long requestQuarterTokens(ChatRequest request) {
        long total = quarterTokens(request.system());
        for (ChatMessage message : request.messages()) {
            if (message.parts().isEmpty()) {
                total += quarterTokens(message.content());
            }
            for (ContentPart part : message.parts()) {
                total += part instanceof ContentPart.TextPart text ? quarterTokens(text.text()) : IMAGE_QUARTER_TOKENS;
            }
            for (ToolCall call : message.toolCalls()) {
                total += quarterTokens(call.name()) + quarterTokens(call.argumentsJson());
            }
        }
        for (ToolSpec tool : request.tools()) {
            total += quarterTokens(tool.name()) + quarterTokens(tool.description())
                    + quarterTokens(tool.parametersJsonSchema());
        }
        return total;
    }

    /** 以 1/4 token 为单位累计，避免逐段取整放大误差。 */
    private static long quarterTokens(String text) {
        return text == null ? 0 : text.codePoints().mapToLong(c -> c < 0x80 ? 1 : 4).sum();
    }
}
