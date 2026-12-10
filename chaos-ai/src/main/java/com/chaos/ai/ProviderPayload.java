package com.chaos.ai;

import java.util.Objects;

/**
 * 厂商原始的助手消息内容，用于下一轮请求时原样回放。
 *
 * <p>部分模型要求把上一轮的推理内容（例如 Claude 的 thinking 块及其签名）原样带回，否则工具调用循环会丢失推理上下文或被拒绝。
 * 适配器在 {@link ChatResponse} 中返回该字段，{@link ChatResponse#toMessage()} 会把它带到助手消息上；
 * 只有 {@link #format()} 与自己相同的适配器会使用它，其它适配器忽略并改用 {@link ChatMessage} 的通用字段，
 * 因此对话在不同厂商之间切换（例如回退到备用模型）仍然可用。
 *
 * <p>内容是不透明的字符串，可以随对话历史一起持久化；不要修改，也不要展示给终端用户。
 *
 * @param format 格式标识，由产生它的适配器定义，例如 {@code anthropic.message.v1}
 * @param data   原始内容
 * @author Michael
 * @since 4.1.0
 */
public record ProviderPayload(String format, String data) {

    public ProviderPayload {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(data, "data");
        if (format.isBlank()) {
            throw new IllegalArgumentException("format must not be blank");
        }
    }

    /**
     * 是否是指定格式。
     */
    public boolean is(String expectedFormat) {
        return format.equals(expectedFormat);
    }
}
