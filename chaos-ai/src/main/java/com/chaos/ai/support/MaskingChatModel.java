package com.chaos.ai.support;

import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ContentPart;
import com.chaos.ai.ModelInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 发送前对用户消息与工具结果做脱敏。多模态用户消息只脱敏文本片段，不改动图片 Base64 数据与图片地址，
 * 避免破坏编码或签名链接。系统提示词由开发者编写、助手消息来自模型，不处理。
 *
 * <p>包装在具体厂商模型外层：同一个逻辑模型回退到私有化部署时可以不脱敏，回退到公有云时脱敏。
 * 注意脱敏后模型看不到原始值，需要模型原样回填这些值的工具调用（例如按手机号查询）会拿到脱敏后的值。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class MaskingChatModel implements ChatModel {

    private final ChatModel delegate;
    private final TextMasker masker;

    public MaskingChatModel(ChatModel delegate, TextMasker masker) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.masker = Objects.requireNonNull(masker, "masker");
    }

    @Override
    public ModelInfo info() {
        return delegate.info();
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        return delegate.chat(mask(request));
    }

    @Override
    public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
        return delegate.stream(mask(request), listener);
    }

    ChatRequest mask(ChatRequest request) {
        List<ChatMessage> messages = new ArrayList<>(request.messages().size());
        for (ChatMessage message : request.messages()) {
            messages.add(switch (message.role()) {
                case USER -> maskUser(message);
                case TOOL -> ChatMessage.toolResult(message.toolCallId(), masker.mask(message.content()));
                default -> message;
            });
        }
        return new ChatRequest(request.system(), messages, request.tools(), request.maxTokens(),
                request.providerOptions(), request.responseFormat(), request.promptRef());
    }

    private ChatMessage maskUser(ChatMessage message) {
        if (message.parts().isEmpty()) {
            return ChatMessage.user(masker.mask(message.content()));
        }
        List<ContentPart> masked = new ArrayList<>(message.parts().size());
        for (ContentPart part : message.parts()) {
            if (part instanceof ContentPart.TextPart text) {
                String value = masker.mask(text.text());
                if (value != null && !value.isBlank()) {
                    masked.add(ContentPart.text(value));
                }
            } else {
                masked.add(part);
            }
        }
        return ChatMessage.user(masked);
    }
}
