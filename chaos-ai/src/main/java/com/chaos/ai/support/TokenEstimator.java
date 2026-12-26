package com.chaos.ai.support;

import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ContentPart;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.ToolCall;
import com.chaos.ai.ToolSpec;

/**
 * 厂商没有返回用量时，按文字量估算 token。
 *
 * <p>ASCII 每 4 个字符、其它字符每个计 1 个 token，每张图片计 1000 个。与厂商账单会有出入，只用于避免漏记。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class TokenEstimator {

    private static final long IMAGE_QUARTER_TOKENS = 4_000;

    private TokenEstimator() {
    }

    /**
     * 厂商返回的用量；没有返回时估算。
     */
    public static TokenUsage usageOf(ChatRequest request, ChatResponse response) {
        if (response.usage().totalTokens() > 0) {
            return response.usage();
        }
        long output = quarterTokens(response.text()) + quarterTokens(response.reasoning());
        for (ToolCall call : response.toolCalls()) {
            output += quarterTokens(call.name()) + quarterTokens(call.argumentsJson());
        }
        return new TokenUsage(tokens(quarterTokens(request)), tokens(output), 0);
    }

    /**
     * 没有完整结果时的估算。
     *
     * @param received 中断之前已经收到的内容，包括推理过程
     */
    public static TokenUsage estimate(ChatRequest request, String received) {
        return new TokenUsage(tokens(quarterTokens(request)), tokens(quarterTokens(received)), 0);
    }

    private static long tokens(long quarterTokens) {
        return (quarterTokens + 3) / 4;
    }

    static long quarterTokens(ChatRequest request) {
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
    static long quarterTokens(String text) {
        return text == null ? 0 : text.codePoints().mapToLong(c -> c < 0x80 ? 1 : 4).sum();
    }
}
